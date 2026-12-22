(ns leihs.borrow.resources.guests
  "Guests of a space reservation: people invited by email to the Outlook
  event of the space, which calendar-sync makes from the reservation
  (reservations.guest_emails). A space is a model of a category with an
  Outlook calendar in admin, its subcategories included."
  (:require [clojure.string :as string]
            [leihs.borrow.time :refer [past-date?]]
            [next.jdbc :as jdbc]
            [next.jdbc.sql :refer [query] :rename {query jdbc-query}]))

(def max-guests 20)

(def ^:private max-candidates 8)

(def ^:private email-pattern #"[^\s@,;<>]+@[^\s@,;<>]+\.[^\s@,;<>]+")

(def ^:private calendar-categories-sql
  "WITH RECURSIVE calendar_categories (id) AS (
     SELECT id FROM model_groups
     WHERE type = 'Category' AND outlook_calendar IS NOT NULL
     UNION
     SELECT model_group_links.child_id
     FROM model_group_links
     JOIN calendar_categories ON calendar_categories.id = model_group_links.parent_id
   )")

(defn space?
  "Resolver of Model.isSpace."
  [{{tx :tx} :request} _ {model-id :id}]
  (-> (jdbc-query tx [(str calendar-categories-sql
                           "SELECT EXISTS (
                              SELECT 1 FROM model_links
                              JOIN calendar_categories ON calendar_categories.id = model_links.model_group_id
                              WHERE model_links.model_id = ?) AS space")
                      model-id])
      first
      :space
      boolean))

(defn- like-escape [s]
  (string/replace s #"[\\%_]" #(str "\\" %)))

(defn candidates
  "People with a leihs account whose name or email has every word of the
  search term, for the guests field: the email first. At most a few, and
  nothing for less than 2 letters."
  [{{tx :tx {auth-entity-id :id} :authenticated-entity} :request} {:keys [search-term]} _]
  (let [term (string/trim (or search-term ""))
        words (->> (string/split term #"\s+") (remove string/blank?) (map like-escape))]
    (if (< (count term) 2)
      []
      (jdbc-query
       tx
       (into [(str "SELECT btrim(users.email) AS email,
                           nullif(concat_ws(' ', users.firstname, users.lastname), '') AS name
                    FROM users
                    WHERE users.account_enabled
                      AND users.delegator_user_id IS NULL
                      AND nullif(btrim(users.email), '') IS NOT NULL
                      AND users.id <> ?
                      -- The mailboxes of the calendars organize the events: never guests.
                      AND lower(btrim(users.email)) NOT IN (
                        SELECT lower(btrim(outlook_calendar)) FROM model_groups
                        WHERE outlook_calendar IS NOT NULL)"
                   (apply str (repeat (count words)
                                      " AND unaccent(concat_ws(' ', users.firstname, users.lastname, users.email))
                                          ILIKE unaccent('%' || ? || '%')"))
                   " ORDER BY lower(users.email) LIKE lower(?) || '%' DESC,
                              users.firstname, users.lastname, users.email
                     LIMIT ?")
              auth-entity-id]
             (concat words [(like-escape term) max-candidates]))))))

(defn- domain [email]
  (some-> email string/trim string/lower-case (string/split #"@") last))

(defn normalize!
  "The guest emails as they are saved: trimmed, in lower case, each once and
  without the person who reserves. Throws unless every email is valid and is
  either the email of a leihs account or of the same domain as the email of
  the person who reserves, so the calendar mailbox never sends invitations
  to anyone outside. The mailbox of a calendar is never a guest: it is the
  organizer of the events."
  [tx booker-id emails]
  (let [booker-email (some-> (jdbc-query tx ["SELECT email FROM users WHERE id = ?" booker-id])
                             first :email string/trim string/lower-case)
        emails (->> emails
                    (map #(string/lower-case (string/trim (or % ""))))
                    (remove string/blank?)
                    distinct
                    (remove #{booker-email})
                    vec)]
    (when-let [invalid (first (remove #(re-matches email-pattern %) emails))]
      (throw (ex-info (str "Not a valid email for a guest: " invalid) {})))
    (when-let [mailbox (->> (jdbc-query tx ["SELECT DISTINCT lower(btrim(outlook_calendar)) AS mailbox
                                             FROM model_groups WHERE outlook_calendar IS NOT NULL"])
                            (map :mailbox)
                            set
                            (#(some % emails)))]
      (throw (ex-info (str "The mailbox of the calendars cannot be a guest: " mailbox) {})))
    (when (> (count emails) max-guests)
      (throw (ex-info (str "At most " max-guests " guests.") {})))
    (when (seq emails)
      (let [known (->> (jdbc-query tx (into [(str "SELECT DISTINCT lower(btrim(email)) AS email
                                                   FROM users
                                                   WHERE account_enabled AND lower(btrim(email)) IN ("
                                                  (string/join ", " (repeat (count emails) "?")) ")")]
                                            emails))
                       (map :email)
                       set)
            allowed? #(or (known %) (and booker-email (= (domain %) (domain booker-email))))]
        (when-let [outside (first (remove allowed? emails))]
          (throw (ex-info (str "A guest must have a leihs account or an email of your own domain: " outside) {})))))
    emails))

(defn save!
  "Puts the guests on the reservations of spaces of a customer order; the
  other reservations of the order get none."
  [tx customer-order-id emails]
  (when (seq emails)
    (jdbc/execute! tx [(str calendar-categories-sql
                            "UPDATE reservations SET guest_emails = ?::text[]
                             WHERE order_id IN (SELECT id FROM orders WHERE customer_order_id = ?)
                               AND model_id IN (
                                 SELECT model_links.model_id FROM model_links
                                 JOIN calendar_categories ON calendar_categories.id = model_links.model_group_id)")
                       (into-array String emails)
                       customer-order-id])))

(defn of-reservation
  "Resolver of Reservation.guests: in their order, with the name of the leihs
  account that has the email, if any."
  [{{tx :tx} :request} _ {reservation-id :id}]
  (jdbc-query tx ["SELECT btrim(guests.email) AS email, account.name
                   FROM reservations
                   CROSS JOIN LATERAL unnest(reservations.guest_emails)
                     WITH ORDINALITY AS guests (email, position)
                   LEFT JOIN LATERAL (
                     SELECT nullif(concat_ws(' ', users.firstname, users.lastname), '') AS name
                     FROM users
                     WHERE lower(btrim(users.email)) = lower(btrim(guests.email))
                     LIMIT 1) AS account ON true
                   WHERE reservations.id = ?
                   ORDER BY guests.position"
                  reservation-id]))

(defn- editable-reservations
  "The given reservations of the customer order whose guests can still change:
  of a space, not over, and neither rejected nor canceled. Locked."
  [tx customer-order-id reservation-ids]
  (->> (jdbc-query
        tx
        (into [(str calendar-categories-sql
                    "SELECT reservations.id, reservations.end_date, reservations.guest_emails,
                            coalesce(reservations.delegated_user_id, reservations.user_id) AS booker_id
                     FROM reservations
                     JOIN orders ON orders.id = reservations.order_id
                     WHERE orders.customer_order_id = ?
                       AND reservations.status IN ('submitted', 'approved', 'signed')
                       AND reservations.model_id IN (
                         SELECT model_links.model_id FROM model_links
                         JOIN calendar_categories ON calendar_categories.id = model_links.model_group_id)
                       AND reservations.id IN ("
                    (string/join ", " (repeat (count reservation-ids) "?")) ")
                     ORDER BY reservations.id
                     FOR UPDATE OF reservations")
               customer-order-id]
              reservation-ids))
       (remove #(past-date? (:end_date %)))))

(defn change!
  "Adds and removes guests of reservations of a customer order. It takes the
  changes, not the whole list, so that reservations with different guests keep
  their own. Only the added ones are checked (see normalize!)."
  [tx customer-order-id reservation-ids add remove-emails]
  (let [ids (distinct reservation-ids)
        key-of #(string/lower-case (string/trim %))
        removed (set (map key-of remove-emails))
        reservations (when (seq ids) (editable-reservations tx customer-order-id ids))]
    (when (or (empty? ids) (not= (count ids) (count reservations)))
      (throw (ex-info "The guests of this reservation can't be changed anymore." {})))
    (doseq [{:keys [id booker_id guest_emails]} reservations]
      (let [added (normalize! tx booker_id add)
            kept (remove (comp removed key-of) guest_emails)
            guests (into (vec kept) (remove (set (map key-of kept)) added))]
        (when (and (seq added) (> (count guests) max-guests))
          (throw (ex-info (str "At most " max-guests " guests.") {})))
        (when (not= guests (vec guest_emails))
          (jdbc/execute! tx ["UPDATE reservations SET guest_emails = ?::text[], updated_at = now() WHERE id = ?"
                             (into-array String guests) id]))))))

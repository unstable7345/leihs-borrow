(ns leihs.borrow.features.customer-orders.guests
  "The guests of the space reservations of an order already sent: who is
  invited to each, and a dialog to add someone who was forgotten."
  (:require
   ["/borrow-ui" :as UI]
   [clojure.set :as set]
   [clojure.string :as string]
   [leihs.borrow.features.current-user.core :as current-user]
   [leihs.borrow.features.customer-orders.reservation-card :refer [period-text]]
   [leihs.borrow.features.shopping-cart.guests :refer [guests-field]]
   [leihs.borrow.lib.errors :as errors]
   [leihs.borrow.lib.re-frame :refer [dispatch reg-event-db reg-event-fx
                                      reg-sub subscribe]]
   [leihs.borrow.lib.translate :refer [set-default-translate-path t]]
   [leihs.core.core :refer [dissoc-in]]
   [re-graph.core :as re-graph]
   [reagent.core :as reagent]
   [shadow.resource :as rc]))

(set-default-translate-path :borrow.rental-show.guests)

(reg-event-db ::open (fn [db [_ reservation-id]] (assoc db ::dialog {:reservation-id reservation-id})))

(reg-event-db ::close (fn [db _] (dissoc db ::dialog)))

(reg-sub ::dialog (fn [db _] (::dialog db)))

(reg-event-fx
 ::save
 (fn [{:keys [db]} [_ {:keys [order-id reservation-ids add remove on-saved]}]]
   (if (and (empty? add) (empty? remove))
     {:dispatch [::close]}
     {:db (update db ::dialog assoc :is-saving? true :refused? false)
      :dispatch [::re-graph/mutate
                 (str
                  (rc/inline "leihs/borrow/features/customer_orders/changeGuests.gql") "\n"
                  (rc/inline "leihs/borrow/features/customer_orders/fragment_rentalProps.gql"))
                 {:id order-id
                  :reservationIds reservation-ids
                  :add add
                  :remove remove
                  :userId (current-user/get-current-profile-id db)}
                 [::on-save on-saved]]})))

;; The messages of guests/normalize! in the server.
(def ^:private guest-refused
  #"^(A guest must have|Not a valid email for a guest|The mailbox of the calendars|At most \d+ guests)")

(reg-event-fx
 ::on-save
 (fn [{:keys [db]} [_ on-saved {{rental :change-guests} :data errors :errors}]]
   (cond
     (nil? errors) {:db (dissoc db ::dialog)
                    :dispatch (conj on-saved rental)}
     ;; An email that can't be invited, or too many: said in the dialog.
     (some #(re-find guest-refused (str (:message %))) errors)
     {:db (update db ::dialog assoc :is-saving? false :refused? true)}
     :else {:db (dissoc-in db [::dialog :is-saving?])
            :dispatch [::errors/add-many errors]})))

(defn- editable? [today {:keys [status end-date]}]
  (and (contains? #{"SUBMITTED" "APPROVED" "SIGNED"} status)
       (>= (compare end-date today) 0)))

(defn- title-of [{:keys [quantity model start-date end-date] :as reservation} date-locale]
  (str (t :!borrow.rental-show.reservation-line.title {:itemCount quantity :itemName (:name model)})
       " · "
       (period-text reservation (js/Date. start-date) (js/Date. end-date) date-locale)))

(defn- dialog [_ {:keys [guests]} _ _ _]
  (let [before (vec guests)
        chosen (reagent/atom before)
        typed (reagent/atom "")
        others? (reagent/atom false)
        emails (fn [people] (set (map (comp string/lower-case :email) people)))]
    (fn [order-id reservation others date-locale on-saved]
      (let [{:keys [is-saving? refused?]} @(subscribe [::dialog])]
        [:> UI/Components.Design.ConfirmDialog
         {:shown true
          :title (t :title)
          :confirmLabel (t :save)
          :confirmIsLoading is-saving?
;; What was typed and not picked counts too: the server says if it is
          ;; no email, instead of losing it without a word.
          :onConfirm #(dispatch [::save {:order-id order-id
                                         :reservation-ids (cond-> [(:id reservation)]
                                                            @others? (into (map :id others)))
                                         :add (vec (set/difference
                                                    (cond-> (emails @chosen)
                                                      (not (string/blank? @typed))
                                                      (conj (string/lower-case (string/trim @typed))))
                                                    (emails before)))
                                         :remove (vec (set/difference (emails before) (emails @chosen)))
                                         :on-saved on-saved}])
          :dismissible true :closeLabel (t :!borrow.terms.close)
          :onDismiss #(dispatch [::close])
          :onCancel #(dispatch [::close])
          :cancelLabel (t :cancel)}
         [:<>
          [:p.fw-bold (title-of reservation date-locale)]
          [guests-field chosen typed]
          (when refused?
            [:div.alert.alert-danger.mt-3.mb-0 {:role "alert"} (t :refused)])
          (when (seq others)
            [:div.form-check.mt-3
             [:input.form-check-input {:type "checkbox"
                                       :id "guests-others"
                                       :checked @others?
                                       :on-change #(reset! others? (-> % .-target .-checked))}]
             [:label.form-check-label {:html-for "guests-others"}
              (t :others {:count (count others)})]])]]))))

(defn guests-section
  "Nothing for an order without spaces. on-saved: event that gets the rental."
  [rental reservations today date-locale on-saved]
  (let [spaces (filter #(and (-> % :model :is-space)
                             (not (#{"CANCELED" "REJECTED"} (:status %))))
                       reservations)
        editable (filter #(and (:is-customer-order rental) (editable? today %)) spaces)
        editable-ids (set (map :id editable))
        shown (filter #(or (editable-ids (:id %)) (seq (:guests %))) spaces)
        open-id (:reservation-id @(subscribe [::dialog]))
        open (first (filter #(= open-id (:id %)) editable))]
    (when (seq shown)
      [:> UI/Components.Design.Section
       {:title (t :title) :collapsible true}
       (when open
         ^{:key open-id}
         [dialog (:id rental) open (remove #(= open-id (:id %)) editable) date-locale on-saved])
       [:div.d-grid.gap-3
        (doall
         (for [{:keys [id guests] :as reservation} shown]
           ^{:key id}
           [:div.d-flex.flex-wrap.align-items-center.justify-content-between.gap-2
            [:div
             [:div.fw-bold (title-of reservation date-locale)]
             [:div (if (seq guests)
                     (string/join ", " (map #(or (:name %) (:email %)) guests))
                     (t :none))]]
            (when (editable-ids id)
              [:button.btn.btn-secondary {:type "button"
                                          :on-click #(dispatch [::open id])}
               (t (if (seq guests) :edit :add))])]))]])))

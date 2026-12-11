(ns leihs.borrow.resources.spaces
  "Spaces (bucs, rooms...): the models of a category with an Outlook calendar
  in admin, its subcategories included, the same ones calendar-sync copies to
  Outlook. Customers see their occupancy of a day side by side, as free or
  occupied steps of 30 minutes, without anything about who reserved."
  (:require [clojure.string :as string]
            [honey.sql :refer [format] :rename {format sql-format}]
            [honey.sql.helpers :as sql]
            [java-time :as jt]
            [leihs.borrow.graphql.target-user :as target-user]
            [leihs.borrow.resources.day-occupancy :as day-occupancy]
            [leihs.borrow.resources.models :as models]
            [leihs.borrow.resources.models.core :refer [base-sqlmap]]
            [leihs.borrow.resources.workdays :as workdays]
            [leihs.core.availability.changes :as ch]
            [next.jdbc.sql :refer [query] :rename {query jdbc-query}]))

(def ^:private space-categories-sql
  "Each model of a category with an Outlook calendar (or of one of its
  subcategories) with the name of the category it is directly in."
  "WITH RECURSIVE calendar_categories (id) AS (
     SELECT id FROM model_groups
     WHERE type = 'Category' AND outlook_calendar IS NOT NULL
     UNION
     SELECT model_group_links.child_id
     FROM model_group_links
     JOIN calendar_categories ON calendar_categories.id = model_group_links.parent_id
   )
   SELECT model_links.model_id, min(model_groups.name) AS category_name
   FROM model_links
   JOIN calendar_categories ON calendar_categories.id = model_links.model_group_id
   JOIN model_groups ON model_groups.id = model_links.model_group_id
   GROUP BY model_links.model_id")

(defn- category-names
  "{model-id category-name} of every space."
  [tx]
  (->> (jdbc-query tx [space-categories-sql])
       (map (juxt :model_id :category_name))
       (into {})))

(defn natural-key
  "Sorts \"Buc 2\" before \"Buc 10\"."
  [s]
  (->> (re-seq #"\d+|\D+" (string/lower-case (or s "")))
       (map #(if (re-matches #"\d+" %) (format "%012d" (biginteger %)) %))
       (apply str)))

(defn get-spaces
  "The spaces the user may reserve, one per model and pool."
  [tx user-id]
  (let [categories (category-names tx)]
    (if (empty? categories)
      []
      (->> (-> base-sqlmap
               (models/merge-reservable-conditions user-id)
               (sql/select-distinct [:inventory_pools.id :inventory_pool_id])
               (sql/where [:in :models.id (keys categories)])
               sql-format
               (->> (jdbc-query tx)))
           (map (fn [{:keys [id name inventory_pool_id]}]
                  {:id (str id "/" inventory_pool_id)
                   :name name
                   :category-name (get categories id)
                   :model-id id
                   :inventory-pool-id inventory_pool_id}))
           (sort-by (juxt #(natural-key (:category-name %))
                          #(natural-key (:name %))
                          #(str (:inventory-pool-id %))))))))

(defn- holiday
  "{:name} of the holiday of the pool on day, nil if there is none."
  [tx pool-id day]
  (-> (sql/select :name)
      (sql/from :holidays)
      (sql/where [:= :inventory_pool_id pool-id]
                 [:<= :start_date day]
                 [:>= :end_date day])
      (sql/order-by :start_date)
      (sql/limit 1)
      sql-format
      (->> (jdbc-query tx))
      first))

(defn closed
  "{:closed :closed-info}: whether the pool is closed on day (a day of the
  week it doesn't open or a holiday) and why, if it says."
  [tx pool-id day]
  (let [w (workdays/get-by-pool-id tx pool-id)
        weekday (-> day jt/day-of-week str string/lower-case)
        holiday* (holiday tx pool-id day)]
    (cond
      holiday* {:closed true
                :closed-info (not-empty (:name holiday*))}
      (and w (not (get w (keyword weekday))))
      {:closed true
       :closed-info (not-empty (get w (keyword (str weekday "_info"))))}
      :else {:closed false :closed-info nil})))

(defn space-day
  "The occupancy of the space on date: closed or not, and the steps of 30
  minutes with the quantity still free (empty for past days and pools only
  offering whole days)."
  [tx user-id {:keys [model-id inventory-pool-id]} date]
  (let [day (ch/local-date date)
        {:keys [closed] :as c} (closed tx inventory-pool-id day)]
    (assoc c
           :date day
           :steps (if (or closed (jt/before? day (ch/local-date)))
                    []
                    (or (day-occupancy/steps-availability
                         tx model-id user-id inventory-pool-id date [])
                        [])))))

;;; GraphQL

(defn spaces
  [{{tx :tx} :request user-id ::target-user/id} _ _]
  (get-spaces tx user-id))

(defn has-spaces?
  "For a User or a Delegation: whether they may reserve some space."
  [{{tx :tx} :request user-id ::target-user/id} _ {value-id :id}]
  (boolean (seq (get-spaces tx (or value-id user-id)))))

(defn day
  [{{tx :tx} :request user-id ::target-user/id} {:keys [date]} space]
  (space-day tx user-id space date))

(ns leihs.borrow.features.spaces.core
  "The occupancy of a day of all spaces side by side (bucs, rooms...), so
  customers see when they are free without opening each one. Occupied times
  say nothing about who reserved. Free times selected in it open the order
  panel of the space (the one of its model page) for that period."
  (:require
   ["/borrow-ui" :as UI]
   ["date-fns" :as df]
   [day8.re-frame.tracing :refer-macros [fn-traced]]
   [leihs.borrow.client.routes :as routes]
   [leihs.borrow.components :as ui]
   [leihs.borrow.features.current-user.core :as current-user]
   [leihs.borrow.features.model-show.core :as model-show]
   [leihs.borrow.lib.errors :as errors]
   [leihs.borrow.lib.helpers :as h]
   [leihs.borrow.lib.re-frame :refer [dispatch reg-event-db reg-event-fx
                                      reg-sub subscribe]]
   [leihs.borrow.lib.routing :as routing]
   [leihs.borrow.lib.translate :as translate :refer [set-default-translate-path t]]
   [re-graph.core :as re-graph]
   [reagent.core :as r]
   [shadow.resource :as rc]))

(set-default-translate-path :borrow.spaces)

(defn- today [] (h/date-format-day (js/Date.)))

; is kicked off from router when this view is loaded
(reg-event-fx
 ::routes/spaces-index
 (fn-traced [{:keys [db]} _]
   {:dispatch-n (list [::model-show/close-order-panel]
                      [::fetch (or (::date db) (today))]
                      [::fetch-mine])}))

(reg-event-fx
 ::fetch
 (fn-traced [{:keys [db]} [_ date]]
   {:db (-> db
            (assoc ::date date ::errors nil)
            ;; the day shown stays while it is fetched again
            (cond-> (not= date (::date db)) (assoc ::spaces nil)))
    :dispatch [::re-graph/query
               (rc/inline "leihs/borrow/features/spaces/getSpaces.gql")
               {:userId (current-user/get-current-profile-id db)
                :date date}
               [::on-fetched date]]}))

(reg-event-db
 ::on-fetched
 (fn-traced [db [_ date {:keys [data errors]}]]
   ;; only for the day still shown
   (if (= date (::date db))
     (assoc db
            ::spaces (:spaces data)
            ;; kept while another day is fetched, for the closed days of the month
            ::pools (->> data :spaces (map :inventory-pool) distinct)
            ::errors errors)
     db)))

(reg-event-fx
 ::fetch-mine
 ; the reservations of the current profile, the ones shown stay meanwhile
 (fn-traced [{:keys [db]} _]
   (let [user-id (current-user/get-current-profile-id db)]
     {:db (cond-> db
            (not= user-id (::mine-of db)) (assoc ::mine nil ::mine-of user-id))
      :dispatch [::re-graph/query
                 (rc/inline "leihs/borrow/features/spaces/getMyReservations.gql")
                 {:userId user-id :from (today)}
                 [::on-fetched-mine user-id]]})))

(reg-event-fx
 ::on-fetched-mine
 (fn-traced [{:keys [db]} [_ user-id {:keys [data errors]}]]
   (cond
     (not= user-id (::mine-of db)) {}
     ;; without the list, rather than one that looks empty
     (seq errors) {:db (assoc db ::mine :failed)
                   :dispatch [::errors/add-many errors]}
     :else {:db (assoc db ::mine
                       (vec (for [{rental :node} (-> data :rentals :edges)
                                  reservation (:reservations rental)
                                  :when (and (-> reservation :model :is-space)
                                             (contains? #{"SUBMITTED" "APPROVED" "SIGNED"}
                                                        (:status reservation)))]
                              (assoc reservation :rental-id (:id rental)))))})))

(reg-event-fx
 ::change-day
 (fn-traced [{:keys [db]} [_ days]]
   {:dispatch [::show-day (if days
                            (-> (::date db) df/parseISO (df/addDays days) h/date-format-day)
                            (today))]}))

(reg-event-fx
 ::show-day
 ; never before today
 (fn-traced [_ [_ date]]
   {:dispatch [::fetch (if (neg? (compare date (today))) (today) date)]}))

(reg-event-fx
 ::select
 ; free times selected in the calendar: {:space-id :start-time :end-time}
 (fn-traced [{:keys [db]} [_ {:keys [space-id start-time end-time] :as selection}]]
   (when-let [space (some #(when (= (:id %) space-id) %) (::spaces db))]
     {:db (assoc db ::selection selection)
      :dispatch [::model-show/open-order-panel-for
                 (-> space :model :id)
                 {:start-date (::date db)
                  :end-date (::date db)
                  :start-time start-time
                  :end-time end-time
                  :pool-id (-> space :inventory-pool :id)}]})))

(reg-event-fx
 ::refetch
 ; the day shown, e.g. after a change of the cart
 (fn-traced [{:keys [db]} _]
   {:dispatch [::fetch (::date db)]}))

(reg-event-fx
 ::dismiss-order-success
 (fn-traced [_ _]
   {:dispatch-n (list [::model-show/dismiss-order-success]
                      ; the new reservation blocks its times now
                      [::refetch])}))

(reg-sub ::date (fn [db _] (::date db)))
(reg-sub ::selection (fn [db _] (::selection db)))
(reg-sub ::spaces (fn [db _] (::spaces db)))
(reg-sub ::mine (fn [db _] (::mine db)))
(reg-sub ::pools (fn [db _] (::pools db)))
(reg-sub ::errors (fn [db _] (::errors db)))

(def ^:private weekdays
  "As numbered by js/Date."
  ["SUNDAY" "MONDAY" "TUESDAY" "WEDNESDAY" "THURSDAY" "FRIDAY" "SATURDAY"])

(defn day-of
  "The day of a Date of the API, which comes with a time
  (\"2026-12-28T00:00:00Z\"), to compare it with others."
  [date]
  (subs date 0 10))

(defn- pool-closed
  "Why the pool is closed on js-date (\"\" without a reason), nil when open.
  The same rule as `closed` in leihs.borrow.resources.spaces."
  [{:keys [workdays holidays]} js-date]
  (let [date (h/date-format-day js-date)
        weekday (get weekdays (.getDay js-date))
        holiday (some #(when (and (<= (compare (day-of (:start-date %)) date) 0)
                                  (>= (compare (:end-date %) date) 0))
                         %)
                      holidays)
        workday (some #(when (= (:day %) weekday) %) workdays)]
    (cond
      holiday (or (:name holiday) "")
      (and workday (not (:open workday))) (or (:info workday) ""))))

(defn- closed-day
  "Why no space can be reserved on js-date, nil when some pool is open."
  [pools js-date]
  (let [reasons (map #(pool-closed % js-date) pools)]
    (when (and (seq reasons) (every? some? reasons))
      (or (some not-empty reasons) ""))))

(defn- ->js-spaces
  "The spaces as the SpacesCalendar wants them, with the pool when the
  spaces are in more than one."
  [spaces]
  (let [several-pools? (->> spaces (map #(-> % :inventory-pool :id)) distinct next)]
    (clj->js
     (map (fn [{:keys [id name category-name model inventory-pool day]}]
            {:id id
             ;; reserving by the hour is for members of a group of the pool
             :bookable (boolean (and (:hourly-reservations inventory-pool)
                                     (:is-member-of-a-group inventory-pool)))
             :maxHours (:max-reservation-hours inventory-pool)
             :name name
             :subtitle (when several-pools? (:name inventory-pool))
             :categoryName category-name
             :href (routing/path-for ::routes/models-show :model-id (:id model))
             :closed (:closed day)
             :closedInfo (:closed-info day)
             :steps (map h/camel-case-keys (:steps day))})
          spaces))))

(defn- ->js-mine
  "The reservations not over yet as the SpacesCalendar wants them, the next
  one first."
  [reservations today now]
  (->> reservations
       (map #(-> % (update :start-date day-of) (update :end-date day-of)))
       (remove (fn [{:keys [end-date end-time]}]
                 (or (neg? (compare end-date today))
                     (and end-time (= end-date today) (<= (compare end-time now) 0)))))
       (sort-by (juxt :start-date #(or (:start-time %) "") #(-> % :model :name) :id))
       (map (fn [{:keys [id rental-id status model inventory-pool
                         start-date end-date start-time end-time]}]
              {:id id
               :spaceId (str (:id model) "/" (:id inventory-pool))
               :name (:name model)
               :pending (= status "SUBMITTED")
               :startDate start-date
               :endDate end-date
               :startTime start-time
               :endTime end-time
               :href (routing/path-for ::routes/rentals-show :rental-id rental-id)}))
       clj->js))

(defn- now-time [] (df/format (js/Date.) "HH:mm"))

(defn- order-panel
  "The order panel of the space selected, with the period selected."
  [panel]
  (let [model @(subscribe [::model-show/model-data @model-show/model-id])
        {:keys [start-date end-date start-time end-time pool-id]} (:initial panel)]
    (when (and model (:is-open? panel))
      [model-show/order-panel
       model
       {:start-date start-date
        :end-date end-date
        :pool-id pool-id
        :quantity 1
        :time-slot {:startTime start-time :endTime end-time}}
       true])))

(defn- order-success [panel]
  [:> UI/Components.Design.ConfirmDialog
   {:shown (boolean (:success? panel))
    :title (t :!borrow.model-show.order-success-notification/title)
    :onConfirm #(dispatch [::dismiss-order-success])
    :dismissible true :closeLabel (t :!borrow.terms.close)
    :onDismiss #(dispatch [::dismiss-order-success])}
   [:p.fw-bold (t :!borrow.model-show.order-success-notification/item-was-added)]])

(defn view []
  (r/with-let [now (r/atom (now-time))
               timer (js/setInterval #(reset! now (now-time)) 30000)]
    (let [date @(subscribe [::date])
          spaces @(subscribe [::spaces])
          mine @(subscribe [::mine])
          pools @(subscribe [::pools])
          errors @(subscribe [::errors])
          panel @(subscribe [::model-show/order-panel-data])
          selection @(subscribe [::selection])
          locale @(subscribe [::translate/date-locale])
          today? (= date (today))]
      [:> UI/Components.Design.PageLayout.ContentContainer {:className "spaces-page"}
       [:> UI/Components.Design.PageLayout.Header {:title (t :title)}]
       (if (seq errors)
         [ui/error-view errors]
         (when date
           [:> UI/Components.SpacesCalendar
            {:dayLabel (-> date df/parseISO (df/format "PPPP" #js {:locale locale}))
             :date (df/parseISO date)
             :minDate (df/parseISO (today))
             :locale locale
             :closedDay #(closed-day pools %)
             :onChangeDate #(dispatch [::show-day (h/date-format-day %)])
             :spaces (some-> spaces ->js-spaces)
             :reservations (if (= mine :failed)
                             js/undefined
                             (some-> mine (->js-mine (today) @now)))
             :allReservationsHref (routing/path-for ::routes/rentals-index)
             :now (when today? @now)
             :canGoBack (not today?)
             :onPreviousDay #(dispatch [::change-day -1])
             :onNextDay #(dispatch [::change-day 1])
             :onToday #(dispatch [::change-day nil])
             :onSelect #(let [{:strs [spaceId startTime endTime]} (js->clj %)]
                          (dispatch [::select {:space-id spaceId
                                               :start-time startTime
                                               :end-time endTime}]))
             ;; the selection stays while its order panel is open
             :selected (when (:is-open? panel)
                         (clj->js {:spaceId (:space-id selection)
                                   :startTime (:start-time selection)
                                   :endTime (:end-time selection)}))
             :txt {:previousDay (t :previous-day)
                   :nextDay (t :next-day)
                   :today (t :today)
                   :chooseDay (t :choose-day)
                   :previousMonth (t :previous-month)
                   :nextMonth (t :next-month)
                   :filter (t :filter)
                   :all (t :all)
                   :loading (t :loading)
                   :noSpaces (t :no-spaces)
                   :free (t :free)
                   :busy (t :busy)
                   :yours (t :yours)
                   :pending (t :!borrow.rental-show.reservation-status-label/SUBMITTED)
                   :mine (t :mine)
                   :mineLoading (t :mine-loading)
                   :mineNone (t :mine-none)
                   :mineShow (t :mine-show)
                   :mineOrder (t :mine-order)
                   :mineAll (t :mine-all)
                   :past (t :past)
                   :closed (t :closed)
                   :outsideHours (t :outside-hours)
                   :wholeDaysOnly (t :whole-days-only)
                   :hint (t :hint)
                   :hintSelect (t :hint-select)}}]))
       [order-panel panel]
       [order-success panel]])
    (finally (js/clearInterval timer))))

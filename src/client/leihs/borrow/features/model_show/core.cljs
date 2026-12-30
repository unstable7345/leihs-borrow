(ns leihs.borrow.features.model-show.core
  (:refer-clojure :exclude [val])
  (:require
   [day8.re-frame.tracing :refer-macros [fn-traced]]
   [clojure.string :as string]
   [reagent.core :as reagent]
   [re-frame.core :as rf]
   [re-frame.std-interceptors :refer [path]]
   [re-graph.core :as re-graph]
   [shadow.resource :as rc]
   [leihs.borrow.lib.re-frame :refer [reg-event-fx
                                      reg-event-db
                                      reg-sub
                                      reg-fx
                                      subscribe
                                      dispatch]]
   [leihs.borrow.lib.translate :refer [t set-default-translate-path] :as translate]
   [leihs.borrow.components :as ui]
   [leihs.borrow.client.routes :as routes]
   [leihs.borrow.lib.routing :as routing]
   [leihs.borrow.lib.errors :as errors]
   ["/borrow-ui" :as UI]
   ["date-fns" :as datefn]
   [leihs.borrow.lib.helpers :as h :refer [spy log]]
   [leihs.borrow.features.favorite-models.events :as favs]
   [leihs.borrow.features.models.model-filter :as filter-modal]
   [leihs.borrow.features.current-user.core :as current-user]
   [leihs.borrow.features.shopping-cart.core :as cart]
   [leihs.borrow.features.shopping-cart.timeout :as timeout]
   [leihs.borrow.features.model-show.availability :as availability]
   [leihs.core.core :refer [dissoc-in flip]]
   [leihs.borrow.lib.prefs :as prefs]
   [leihs.borrow.lib.day-occupancy :as occupancy]
   [leihs.borrow.lib.period-availability :as period]
   ["autolinker" :as autolinker]))

; TODO: 
; * separate fetching of page & calendar data
; * use plain reg-event-fx for the calendar part (no kebab)

(set-default-translate-path :borrow.model-show)

(def model-id (atom nil))

(def max-date availability/max-date)

; is kicked off from router when this view is loaded
(reg-event-fx
 ::routes/models-show
 (fn-traced
   [{:keys [db]} [_ args]]
   (reset! model-id (get-in args [:route-params :model-id]))
   {:dispatch [::fetch]
    :db (assoc-in db [::data :order-panel] nil)}))

(reg-event-fx
 ::fetch
 (fn-traced [{:keys [db]} _]
   {:dispatch
    [::re-graph/query
     (rc/inline "leihs/borrow/features/model_show/getModelShow.gql")
     {:modelId @model-id, :userId (current-user/get-current-profile-id db)}
     [::on-fetched-data]]
    :db (assoc-in db [::errors @model-id] nil)}))

(defn pool-ids-with-reservable-quantity [db model-id]
  (let [quants (get-in db
                       [:ls
                        ::data
                        model-id
                        :total-reservable-quantities])]
    (->> quants
         (filter #(-> % :quantity (> 0)))
         (map #(-> % :inventory-pool :id)))))

(reg-event-fx
 ::on-fetched-data
 (fn-traced [{:keys [db]} [_ {:keys [data errors]}]]
   (let [now (js/Date.)
         opts (get-in db [:ls ::filter-modal/options])
         start-date (:start-date opts)
         end-date (:end-date opts)
         user-id (current-user/get-current-profile-id db)
         filter-start-date (some-> start-date datefn/parseISO)
         filter-end-date (some-> end-date datefn/parseISO)
         initial-start-date (or filter-start-date now)
         initial-end-date (or filter-end-date
                              (datefn/addDays initial-start-date 1))
         start-of-current-month (datefn/startOfMonth now)
         fetch-until-date (-> initial-end-date
                              availability/with-future-buffer)]
     (if errors
       {:db (assoc-in db [::errors @model-id] errors)}
       {:db (assoc-in db [:ls ::data @model-id]
                      (cond-> (:model data)
                        ; opened with times (see ::open-order-panel-for)
                        (get-in db [::data :order-panel :time-window])
                        (assoc :time-window (get-in db [::data :order-panel :time-window]))))
        :dispatch [::fetch-availability
                   user-id
                   (h/date-format-day start-of-current-month)
                   (h/date-format-day fetch-until-date)]}))))

(defn time-window [db]
  (get-in db [:ls ::data @model-id :time-window]))

(reg-event-fx
 ::fetch-availability
 (fn-traced [{:keys [db]} [_ user-id start-date end-date replace?]]
   (let [model-id @model-id
         window (time-window db)
         pool-ids (pool-ids-with-reservable-quantity db model-id)
         start-date-exceeds-max? (> (js/Date. start-date) max-date)
         end-or-max-date (if (> (js/Date. end-date) max-date)
                           (h/date-format-day max-date)
                           end-date)]
     (cond
       (empty? pool-ids)
       {:db (update-in db [:ls ::data model-id]
                       #(merge %
                               {:availability []
                                :availability-ready? true}))}
       start-date-exceeds-max?
       {:db (update-in db [:ls ::data model-id]
                       #(availability/set-loading-as-ended % end-date false))}
       :else
       {:db (assoc-in db
                      [:ls ::data model-id :fetching-until-date]
                      end-date)
        :dispatch [::re-graph/query
                   (rc/inline "leihs/borrow/features/model_show/getAvailability.gql")
                   {:modelId model-id
                    :userId user-id
                    :poolIds pool-ids
                    :startDate start-date
                    :endDate end-or-max-date
                    :startTime (:start-time window)
                    :endTime (:end-time window)}
                   [::on-fetched-availability end-date window replace?]]}))))

(reg-event-fx
 ::on-fetched-availability
 (fn-traced [{:keys [db]}
             [_  end-date window replace? {{{new-availability :availability} :model} :data
                                           errors :errors}]]
   (cond
     ; fetched for a time slot which is not selected anymore
     (not= window (time-window db))
     {}
     errors
     {:db (update-in db [:ls ::data @model-id]
                     #(availability/set-loading-as-ended % end-date false))
      :dispatch [::errors/add-many errors]}
     :else
     {:db (-> db
              (update-in [:ls ::data @model-id]
                         #(-> %
                              (cond-> replace? (assoc :availability []))
                              (availability/update-availability new-availability)
                              (availability/set-loading-as-ended end-date true)
                              (assoc :availability-ready? true))))})))

(reg-event-fx
 ::ensure-availability-fetched-until
 (fn-traced [{:keys [db]} [_ user-id requested-date]]
   (let [model (get-in db [:ls ::data @model-id])
         max-fetched-or-fetching (js/Date. (or (:fetching-until-date model) (:fetched-until-date model)))
         range-start (datefn/addDays max-fetched-or-fetching 1)
         range-end (availability/with-future-buffer requested-date)]
     (when (datefn/isAfter requested-date max-fetched-or-fetching)
       {:dispatch [::fetch-availability
                   user-id
                   (-> range-start h/date-format-day)
                   (-> range-end h/date-format-day)]}))))

(reg-event-fx
 ::change-time-slot
 (fn-traced [{:keys [db]} [_ user-id time-slot]]
   (let [window (when (period/calendar-window? time-slot)
                  {:start-time (:startTime time-slot)
                   :end-time (:endTime time-slot)})
         model (get-in db [:ls ::data @model-id])]
     (when (not= window (:time-window model))
       {:db (-> db
                (assoc-in [:ls ::data @model-id :time-window] window)
                (assoc-in [:ls ::data @model-id :fetching-until-date] nil))
        ; refetch the already loaded range for the new time slot, replacing the old data on arrival
        :dispatch [::fetch-availability
                   user-id
                   (-> (js/Date.) datefn/startOfMonth h/date-format-day)
                   (or (:fetched-until-date model)
                       (-> (js/Date.) availability/with-future-buffer h/date-format-day))
                   true]}))))

(reg-event-fx
 ::refetch-availability
 ; the already loaded range again, e.g. after a change of the cart
 (fn-traced [{:keys [db]} _]
   (when-let [until-date (get-in db [:ls ::data @model-id :fetched-until-date])]
     {:dispatch [::fetch-availability
                 (current-user/get-current-profile-id db)
                 (-> (js/Date.) datefn/startOfMonth h/date-format-day)
                 until-date
                 true]})))

(reg-event-db
 ::clear-availability
 (fn-traced [db _]
   (update-in db [:ls ::data @model-id]
              #(merge % {:availability []
                         :availability-ready? false}))))

(reg-event-fx
 ::favorite-model
 (fn-traced
   [_ [_ model-id]]
   {:dispatch [::favs/favorite-model model-id [:ls ::data model-id :is-favorited]]}))

(reg-event-fx
 ::unfavorite-model
 (fn-traced
   [_ [_ model-id]]
   {:dispatch [::favs/unfavorite-model model-id [:ls ::data model-id :is-favorited]]}))

(reg-event-fx
 ::open-order-panel
 (fn-traced [{:keys [db]} [_ user-id]]
   {:db (assoc-in db [::data :order-panel] {:is-open? true})
    ; the order panel always starts with "whole day" (by the hour follows
    ; from the panel in pools offering it)
    :dispatch-n (list [::period/clear]
                      [::occupancy/clear]
                      [::change-time-slot user-id nil])}))

(reg-event-fx
 ::open-order-panel-for
 ; The order panel of a model outside of its page (e.g. from the spaces
 ; calendar), with a period given: {:start-date :end-date "yyyy-MM-dd",
 ; :start-time :end-time "HH:mm", :pool-id}. The model is fetched first, the
 ; panel shows once its availability is there.
 (fn-traced [{:keys [db]} [_ id {:keys [start-time end-time] :as initial}]]
   (reset! model-id id)
   {:db (-> db
            (assoc-in [::data :order-panel]
                      {:is-open? true
                       :initial initial
                       :time-window (when start-time
                                      {:start-time start-time :end-time end-time})})
            (update-in [:ls ::data] dissoc id))
    :dispatch-n (list [::period/clear]
                      [::occupancy/clear]
                      [::fetch])}))

(reg-event-db
 ::close-order-panel
 (fn-traced [db]
   (assoc-in db [::data :order-panel] nil)))

(reg-event-db
 ::order-success
 (fn-traced [db]
   (-> db
       (assoc-in [::data :order-panel] {:success? true}))))

(reg-event-fx
 ::dismiss-order-success
 (fn-traced [{:keys [db]} _]
   {:db (-> db
            (assoc-in [::data :order-panel] nil))}))

(reg-sub
 ::order-panel-data
 (fn [db]
   (get-in db [::data :order-panel])))

(reg-sub ::model-data
         (fn [db [_ id]]
           (get-in db [:ls ::data id])))

(reg-sub
 ::errors
 (fn [db [_ id]]
   (get-in db [::errors id])))

(reg-sub ::current-profile
         :<- [::current-user/current-profile]
         (fn [x _] x))

(reg-sub ::can-change-profile?
         :<- [::current-user/can-change-profile?]
         (fn [x _] x))

(reg-sub
 ::inventory-pools
 (fn [[_ id] _]
   [(rf/subscribe [::model-data id])
    (rf/subscribe [::current-profile])])
 (fn [[model current-profile] _]
   (letfn [(assoc-reservable-quantity [pool]
             (assoc pool
                    :total-reservable-quantity
                    (->> model
                         :total-reservable-quantities
                         (filter #(-> % :inventory-pool :id (= (:id pool))))
                         first
                         :quantity)))
           (assoc-suspension [pool]
             (let [is-suspended? (some #(= (-> % :inventory-pool :id) (-> pool :id)) (:suspensions current-profile))]
               (merge pool
                      (when is-suspended? {:user-is-suspended true}))))]
     (->> model
          :availability
          (map :inventory-pool)
          (map assoc-reservable-quantity)
          (map assoc-suspension)))))

(reg-event-fx
 ::model-create-reservation
 (fn-traced [{:keys [db]} [_ args]]
   {:db
    (-> db
        (assoc-in [:ls ::cart/data :pending-count] (:quantity args))
        (assoc-in [::data :order-panel :is-saving?] true))
    :dispatch
    [::re-graph/mutate
     (rc/inline
      "leihs/borrow/features/model_show/createReservationMutation.gql") args
     [::on-mutation-result args]]}))

(reg-event-fx
 ::on-mutation-result
 (fn-traced [{:keys [db]} [_ {user-id :userId :as args} {:keys [data errors]}]]
   (if errors
     {:db (-> db
              (dissoc-in [:ls ::cart/data :pending-count])
              (assoc-in [::data :order-panel :is-saving?] false))
      :dispatch [::errors/add-many errors]}
     {:db (assoc-in db [:ls ::data @model-id :time-window] nil)
      :dispatch-n (list [::clear-availability]
                        [::fetch-availability
                         user-id
                         (-> (js/Date.)
                             datefn/startOfMonth
                             h/date-format-day)
                         (-> args
                             :endDate
                             datefn/parseISO
                             availability/with-future-buffer
                             h/date-format-day)]
                        [::timeout/refresh]
                        [::order-success data])})))

(defn order-panel
  [model filters shown?]
  (let [form-valid? (reagent/atom false)]
    (fn [model filters shown?]
      (let [now (js/Date.)
            current-profile @(subscribe [::current-profile])
            can-change-profile? @(subscribe [::can-change-profile?])
            profile-name (when can-change-profile? (:name current-profile))
            text-locale @(subscribe [::translate/text-locale])
            date-locale @(subscribe [::translate/date-locale])
            filter-start-date (some-> filters :start-date datefn/parseISO)
            filter-end-date (some-> filters :end-date datefn/parseISO)
            initial-start-date (or filter-start-date now)
            time-slot (some-> filters :time-slot clj->js)
            initial-end-date (or filter-end-date
                                 (datefn/addDays initial-start-date 1))
            fetched-until-date (-> model
                                   :fetched-until-date
                                   js/Date.
                                   datefn/endOfDay)
            show-day-quants @(subscribe [::prefs/show-day-quants])
            on-show-day-quants-change #(dispatch [::prefs/set-show-day-quants %])
            user-id (:id current-profile)
            pools @(subscribe [::inventory-pools (:id model)])
            availability-ready? (:availability-ready? model)
            on-cancel #(dispatch [::close-order-panel])
            on-submit (fn [jsargs]
                        (let [args (js->clj jsargs :keywordize-keys true)]
                          (dispatch [::model-create-reservation
                                     {:modelId (:id model)
                                      :startDate (h/date-format-day (:startDate args))
                                      :endDate (h/date-format-day (:endDate args))
                                      :quantity (int (:quantity args))
                                      :poolIds [(:poolId args)]
                                      :startTime (-> args :timeSlot :startTime)
                                      :endTime (-> args :timeSlot :endTime)
                                      :userId user-id}])))
            on-validate (fn [v] (reset! form-valid? v))
            order-panel-data @(subscribe [::order-panel-data])
            is-saving? (:is-saving? order-panel-data)]

        (when availability-ready?
          [:> UI/Components.Design.ModalDialog {:shown shown?
                                                :dismissible true :closeLabel (t :!borrow.terms.close)
                                                :on-dismiss on-cancel
                                                :title (t :order-dialog/title)
                                                :class "ui-booking-calendar"}
           [:> UI/Components.Design.ModalDialog.Body
            [:> UI/Components.OrderPanel
             {:initialQuantity (or (:quantity filters) 1),
              :initialTimeSlot time-slot
              :initialStartDate initial-start-date,
              :initialEndDate initial-end-date,
              :maxDateLoaded fetched-until-date,
              :profileName profile-name
              :maxDateTotal max-date
              :onCalendarNavigate (fn [date-object]
                                    (let [until-date (get (js->clj date-object) "date")]
                                      (dispatch [::ensure-availability-fetched-until user-id until-date])))
              :onDatesChange (fn [formValues]
                               (let [end-date (get (js->clj formValues) "endDate")]
                                 (dispatch [::ensure-availability-fetched-until user-id end-date])))
              :initialInventoryPoolId (:pool-id filters)
              :inventoryPools (map h/camel-case-keys pools)
              :initialShowDayQuants (or show-day-quants false)
              :onShowDayQuantsChange on-show-day-quants-change
              :onTimeSlotChange (fn [jsargs]
                                  (dispatch [::change-time-slot
                                             user-id
                                             (-> jsargs (js->clj :keywordize-keys true) :timeSlot)]))
              :periodAvailability (clj->js @(subscribe [::period/result]))
              :onPeriodChange #(dispatch [::period/fetch {:model-id (:id model) :user-id user-id} %])
              :dayOccupancy (clj->js (h/camel-case-keys @(subscribe [::occupancy/result])))
              :onOccupancyDayChange #(dispatch [::occupancy/fetch {:model-id (:id model) :user-id user-id} %])
              :onSubmit on-submit
              :onValidate on-validate
              :modelData (h/camel-case-keys model)
              :locale text-locale
              :dateLocale date-locale
              :txt (cart/order-panel-texts)}]]
           [:> UI/Components.Design.ModalDialog.Footer
            [:button.btn.btn-primary {:form :order-dialog-form :type :submit :disabled is-saving? :class (when (not @form-valid?) "disabled pe-auto")}
             (when is-saving? [:> UI/Components.Design.Spinner]) " "
             (t :order-dialog/add)]
            [:button.btn.btn-secondary {:on-click on-cancel} (t :order-dialog/cancel)]]])))))

(defn name-without-manufacturer
  "The name of a model starts with its manufacturer (\"Beyerdynamic M-160\");
  the page shows the manufacturer under the name, so the name goes without it."
  [{model-name :name manufacturer :manufacturer :as model}]
  (let [prefix (some-> manufacturer string/trim not-empty (str " "))]
    (cond-> model
      (and prefix (string/starts-with? model-name prefix))
      (assoc :name (subs model-name (count prefix))))))

(defn enrich-recommends-with-href [m filters]
  (update-in m
             [:recommends :edges]
             (flip map)
             #(assoc-in %
                        [:node :href]
                        (routing/path-for ::routes/models-show
                                          :model-id
                                          (-> % :node :id)
                                          :query-params filters))))

(defn autolink-description [model]
  (assoc model :description (autolinker/link (:description model) (clj->js {:sanitizeHtml true}))))

(defn order-success-notification [order-panel-data]
  [:> UI/Components.Design.ConfirmDialog
   {:shown (:success? order-panel-data)
    :title (t :order-success-notification/title)
    :onConfirm #(dispatch [::dismiss-order-success])
    :dismissible true :closeLabel (t :!borrow.terms.close)
    :onDismiss #(dispatch [::dismiss-order-success])}
   [:<>
    [:p.fw-bold
     (t :order-success-notification/item-was-added)]]])

(defn view
  []
  (let [routing @(subscribe [:routing/routing])
        model-id (get-in routing [:bidi-match :route-params :model-id])
        filters @(subscribe [::filter-modal/options])
        model @(subscribe [::model-data model-id])
        errors @(subscribe [::errors model-id])
        order-panel-data @(subscribe [::order-panel-data])
        is-loading? (not (or model errors))
        availability-ready? (:availability-ready? model)
        any-availability? (boolean (seq (:availability model)))
        current-profile @(subscribe [::current-profile])
        user-id (:id current-profile)]
    [:> UI/Components.Design.PageLayout.ContentContainer
     (cond
       is-loading? [ui/loading (t :loading)]
       errors [ui/error-view errors]
       :else
       [:<>
        [:> UI/Components.ModelShow {:model (-> model
                                                name-without-manufacturer
                                                h/camel-case-keys
                                                (enrich-recommends-with-href filters)
                                                autolink-description)
                                     :t {:description (t :description)
                                         :properties (t :properties)
                                         :documents (t :documents)
                                         :contents (t :contents)
                                         :compatibles (t :compatibles)
                                         :addItemToCart (t :add-item-to-cart)
                                         :addToFavorites (t :add-to-favorites)
                                         :removeFromFavorites (t :remove-from-favorites)
                                         :previousImage (t :previous-image)
                                         :nextImage (t :next-image)}
                                     :currentFilters (h/camel-case-keys filters)
                                     :onClickFavorite #(dispatch
                                                        [(if (:is-favorited model)
                                                           ::unfavorite-model
                                                           ::favorite-model) (:id model)])
                                     :onOrderClick #(dispatch [::open-order-panel user-id filters])
                                     :isAddButtonEnabled (and availability-ready? any-availability?)
                                     :isFavoriteButtonEnabled (and availability-ready? any-availability?)
                                     :buttonInfo (when (and availability-ready? (not any-availability?)) (t :not-available-for-current-profile))}]

        ; NOTE: order panel is inside a modal, so we dont need to pass it through as a child to `ModelShow` 
        [order-panel model filters (:is-open? order-panel-data)]

        [order-success-notification order-panel-data]])]))

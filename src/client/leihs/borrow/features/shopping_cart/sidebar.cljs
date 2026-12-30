(ns leihs.borrow.features.shopping-cart.sidebar
  "The cart at the right edge of the other pages, on large screens: what is in
  it with its photo, one more or one less of each, and the way to the cart."
  (:require
   ["/borrow-ui" :as UI]
   [day8.re-frame.tracing :refer-macros [fn-traced]]
   [leihs.borrow.client.routes :as routes]
   [leihs.borrow.features.current-user.core :as current-user]
   [leihs.borrow.features.model-show.core :as model-show]
   [leihs.borrow.features.shopping-cart.core :as cart]
   [leihs.borrow.features.shopping-cart.timeout :as timeout]
   [leihs.borrow.features.spaces.core :as spaces]
   [leihs.borrow.lib.errors :as errors]
   [leihs.borrow.lib.helpers :as h]
   [leihs.borrow.lib.re-frame :refer [dispatch reg-event-fx reg-sub subscribe]]
   [leihs.borrow.lib.routing :as routing]
   [leihs.borrow.lib.translate :as translate :refer [set-default-translate-path t]]
   [leihs.core.core :refer [dissoc-in]]
   [re-graph.core :as re-graph]
   [shadow.resource :as rc]))

(set-default-translate-path :borrow.shopping-cart.sidebar)

(defn- current-page [db]
  (get-in db [:routing/routing :bidi-match]))

(defn- no-more-available?
  "Whether the server refused because all of them are taken (the message is
  the one of `create` in leihs.borrow.resources.reservations)."
  [errors]
  (some #(= (:message %) "Desired quantity is not available anymore.") errors))

(defn- start-change [db line-id quantity]
  (-> db
      (assoc ::pending line-id)
      (dissoc ::unavailable)
      (assoc-in [:ls ::cart/data :pending-count] quantity)))

(defn- end-change [db]
  (-> db
      (dissoc ::pending)
      (dissoc-in [:ls ::cart/data :pending-count])))

(reg-event-fx
 ::add-one
 ; one more of a line of the cart: same model, pool and period
 (fn-traced [{:keys [db]} [_ line-id [{:keys [model inventory-pool] :as line}]]]
   (when-not (::pending db)
     {:db (start-change db line-id 1)
      :dispatch [::re-graph/mutate
                 (rc/inline "leihs/borrow/features/shopping_cart/addReservation.gql")
                 {:modelId (:id model)
                  :poolIds [(:id inventory-pool)]
                  :startDate (spaces/day-of (:start-date line))
                  :endDate (spaces/day-of (:end-date line))
                  :startTime (:start-time line)
                  :endTime (:end-time line)
                  :userId (current-user/get-current-profile-id db)}
                 [::on-added line-id (:id model)]]})))

(reg-event-fx
 ::on-added
 (fn-traced [{:keys [db]} [_ line-id model-id {:keys [data errors]}]]
   (let [db (end-change db)]
     (cond
       (no-more-available? errors)
       {:db (assoc db ::unavailable {:line-id line-id :page (current-page db)})}

       errors
       {:db db :dispatch [::errors/add-many errors]}

       :else
       {:db (update-in db [:ls ::cart/data :reservations] concat (:create-reservation data))
        :dispatch-n (list [::timeout/refresh]
                          [::refresh-page model-id])}))))

(reg-event-fx
 ::remove-one
 (fn-traced [{:keys [db]} [_ line-id res-lines]]
   (when-not (::pending db)
     (let [invalid-ids (set (get-in db [:ls ::cart/data :invalid-reservation-ids]))
           ids (map :id res-lines)
           ; when only some of them are invalid, one of those goes first
           id (or (some invalid-ids ids) (last ids))]
       {:db (start-change db line-id -1)
        :dispatch [::re-graph/mutate
                   (rc/inline "leihs/borrow/features/shopping_cart/deleteReservationLines.gql")
                   {:ids [id]}
                   [::on-removed (-> res-lines first :model :id)]]}))))

(reg-event-fx
 ::on-removed
 (fn-traced [{:keys [db]} [_ model-id {{ids :delete-reservation-lines} :data errors :errors}]]
   (let [db (end-change db)]
     (if errors
       {:db db :dispatch [::errors/add-many errors]}
       {:db (update-in db [:ls ::cart/data :reservations]
                       (partial remove #((set ids) (:id %))))
        :dispatch-n (list [::timeout/refresh]
                          [::refresh-page model-id])}))))

(reg-event-fx
 ::refresh-page
 ; what is in the cart is not free anymore in the calendars of the page shown
 (fn-traced [{:keys [db]} [_ model-id]]
   (let [{:keys [handler route-params]} (current-page db)]
     (cond
       (and (= handler ::routes/models-show) (= (:model-id route-params) model-id))
       {:dispatch [::model-show/refetch-availability]}

       (= handler ::routes/spaces-index)
       {:dispatch [::spaces/refetch]}))))

(reg-sub ::pending (fn [db _] (::pending db)))

(reg-sub ::unavailable-line-id
         ; until another page is opened
         (fn [db _]
           (let [{:keys [line-id page]} (::unavailable db)]
             (when (= page (current-page db)) line-id))))

(reg-sub ::shown?
         :<- [:routing/current-handler]
         :<- [::cart/empty?]
         (fn [[handler empty?] _]
           (and (some? handler)
                (not= handler ::routes/shopping-cart)
                (not empty?))))

(defn view []
  (let [data @(subscribe [::cart/data])
        grouped (map (fn [[line-key res-lines]] [(pr-str line-key) res-lines])
                     @(subscribe [::cart/reservations-grouped]))
        lines (into {} grouped)
        invalid-ids (set (:invalid-reservation-ids data))
        pending @(subscribe [::pending])
        unavailable-line-id @(subscribe [::unavailable-line-id])
        date-locale @(subscribe [::translate/date-locale])]
    [:> UI/Components.Design.CartSidebar
     {:title (t :!borrow.shopping-cart.title)
      :summary (t :item-count {:count (count (:reservations data))})
      :warning (when (seq invalid-ids)
                 (t :!borrow.shopping-cart.line/invalid-items-warning
                    {:invalidItemsCount (count invalid-ids)}))
      :cartHref (routing/path-for ::routes/shopping-cart)
      :items (for [[line-id res-lines] grouped
                   :let [{:keys [model start-date end-date start-time end-time]} (first res-lines)
                         start (js/Date. start-date)
                         end (js/Date. end-date)
                         invalid? (every? invalid-ids (map :id res-lines))]]
               {:id line-id
                :name (:name model)
                :href (routing/path-for ::routes/models-show :model-id (:id model))
                :imgSrc (or (get-in model [:cover-image :image-url])
                            (get-in model [:images 0 :image-url]))
                :info (if start-time
                        (h/format-period start end start-time end-time date-locale)
                        (h/format-date-range start end date-locale))
                :isInvalid invalid?
                :quantity (count res-lines)
                ; there is only one of a room, and no more of what is not valid
                :canAdd (not (or (:is-space model) invalid?))
                :isPending (= line-id pending)
                :message (when (= line-id unavailable-line-id) (t :no-more-available))})
      :onAdd #(dispatch [::add-one % (get lines %)])
      :onRemove #(dispatch [::remove-one % (get lines %)])
      :txt {:goToCart (t :go-to-cart)
            :addOne (t :add-one)
            :removeOne (t :remove-one)
            :remove (t :remove)}}]))

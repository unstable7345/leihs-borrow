(ns leihs.borrow.features.customer-orders.show
  (:require
   ["/borrow-ui" :as UI]
   ["date-fns" :as date-fns]
   [day8.re-frame.tracing :refer-macros [fn-traced]]
   [leihs.borrow.client.routes :as routes]
   [leihs.borrow.components :as ui]
   [leihs.borrow.features.current-user.core :as current-user]
   [leihs.borrow.features.customer-orders.core :as rentals]
   [leihs.borrow.features.customer-orders.guests :as guests]
   [leihs.borrow.features.customer-orders.repeat-order :as repeat-order]
   [leihs.borrow.features.customer-orders.reservation-card :refer [period-text
                                                                   reservation-card]]
   [leihs.borrow.features.customer-orders.status-summary :refer [status-summary]]
   [leihs.borrow.lib.errors :as errors]
   [leihs.borrow.lib.re-frame :refer [dispatch reg-event-db reg-event-fx
                                      reg-sub subscribe]]
   [leihs.borrow.lib.routing :as routing]
   [leihs.borrow.lib.translate :as translate :refer [set-default-translate-path
                                                     t]]
   [leihs.core.core :refer [dissoc-in]]
   [re-graph.core :as re-graph]
   [shadow.resource :as rc]))

(set-default-translate-path :borrow.rental-show)

; is kicked off from router when this view is loaded
(reg-event-fx
 ::routes/rentals-show
 (fn-traced [{:keys [db]} [_ args]]
   (let [order-id (get-in args [:route-params :rental-id])]
     {:dispatch [::re-graph/query
                 (str
                  (rc/inline "leihs/borrow/features/customer_orders/customerOrderShow.gql") "\n"
                  (rc/inline "leihs/borrow/features/customer_orders/fragment_rentalProps.gql"))
                 {:id order-id
                  :userId (current-user/get-current-profile-id db)}
                 [::on-fetched-data order-id]]
      :db (-> db
              (assoc-in [::errors order-id] nil)
              (dissoc ::repeat-order/data ::guests/dialog))})))

(reg-event-db
 ::on-fetched-data
 (fn-traced [db [_ order-id {:keys [data errors]}]]
   (-> db
       (update-in , [::data order-id] (fnil identity {}))
       (cond-> errors (assoc-in , [::errors order-id] errors))
       (assoc-in , [::data order-id] (into (sorted-map) (:rental data))))))

(reg-event-db
 ::open-cancellation-dialog
 (fn-traced [db]
   (assoc-in db [::data :cancellation-dialog] {:show true :chosen #{}})))

;; The choice is always worked out from the db, never from what is rendered: with
;; quick clicks the rendered one may be old, and the wrong days get canceled.
(reg-event-db
 ::toggle-to-cancel
 (fn-traced [db [_ id]]
   (update-in db [::data :cancellation-dialog :chosen]
              #((if (contains? % id) disj conj) % id))))

(reg-event-db
 ::toggle-all-to-cancel
 (fn-traced [db [_ all-ids]]
   (update-in db [::data :cancellation-dialog :chosen]
              #(if (= % all-ids) #{} all-ids))))

(reg-event-db
 ::close-cancellation-dialog
 (fn-traced [db]
   (dissoc-in db [::data :cancellation-dialog])))

(reg-event-fx
 ::cancel-order
 (fn-traced [{:keys [db]} [_ id pending-ids]]
   {:db (-> db
            (assoc-in [::data :cancellation-dialog :is-saving?] true))
    :dispatch [::re-graph/mutate
               (str
                (rc/inline "leihs/borrow/features/customer_orders/cancelOrder.gql") "\n"
                (rc/inline "leihs/borrow/features/customer_orders/fragment_rentalProps.gql"))
               {:id id
                ;; a single one is not chosen, the dialog just shows it
                :reservationIds (if (next pending-ids)
                                  (filterv pending-ids
                                           (get-in db [::data :cancellation-dialog :chosen]))
                                  (vec pending-ids))
                :userId (current-user/get-current-profile-id db)}
               [::on-cancel-order]]}))

(reg-event-fx
 ::on-cancel-order
 (fn-traced [{:keys [db]} [_ {{rental :cancel-order} :data errors :errors}]]
   (if errors
     {:dispatch [::errors/add-many errors]
      :db (-> db
              (dissoc-in [::data :cancellation-dialog :is-saving?]))}

     {:db (-> db
              (assoc-in [::data (:id rental)] (into (sorted-map) rental))
              (dissoc-in [::data :cancellation-dialog]))})))

;; An order that came back changed from the server.
(reg-event-db
 ::on-rental-changed
 (fn-traced [db [_ rental]]
   (assoc-in db [::data (:id rental)] (into (sorted-map) rental))))

(reg-sub ::data
         (fn [db [_ id]] (get-in db [::data id])))

(reg-sub ::errors
         (fn [db [_ id]] (get-in db [::errors id])))

(reg-sub ::reservations
         (fn [[_ id]] (subscribe [::data id]))
         (fn [co _] #_(h/log co) (:reservations co)))

(reg-sub ::reservations-sorted
         (fn [[_ id]] (subscribe [::reservations id]))
         (fn [lines _]
           (->> lines
                (sort-by
                 (fn [line]
                   [(get-in line [:start-date])
                    (str (get-in line [:start-time]))
                    (get-in line [:inventory-pool :name])
                    (get-in line [:model :name])
                    (get-in line [:actual-end-date])])))))

(reg-sub ::cancellation-dialog-data
         (fn [db _] (get-in db [::data :cancellation-dialog])))

(reg-sub ::current-profile-id
         :<- [::current-user/current-profile-id]
         (fn [current-profile-id _] current-profile-id))

(reg-sub ::can-change-profile?
         :<- [::current-user/can-change-profile?]
         (fn [can-change-profile? _] can-change-profile?))

(defn- today-iso []
  (date-fns/format (js/Date.) "yyyy-MM-dd"))

;; What can be canceled: in approval or approved, not handed over and not
;; expired (the server checks the same in orders/cancel).
(defn- pending? [today reservation]
  (and (contains? #{"SUBMITTED" "APPROVED"} (:status reservation))
       (>= (compare (:end-date reservation) today) 0)))

(defn- cancellation [rental reservations]
  (let [today (today-iso)
        pending (when (:is-customer-order rental)
                  (filter #(pending? today %) reservations))]
    {:pending pending
     ;; part of the order stays
     :partial? (boolean (some #(not (or (pending? today %) (= "CANCELED" (:status %))))
                              reservations))}))

(defn- cancel-label
  "A single reservation is the order itself; with more of them it says so."
  [{:keys [pending partial?]}]
  (t (if (or partial? (next pending))
       :cancel-reservations-action-label
       :cancel-action-label)))

(defn- pending-label [{:keys [quantity model option start-date end-date] :as reservation} date-locale]
  [:<>
   (t :reservation-line.title {:itemCount quantity :itemName (:name (or model option))})
   " · "
   (period-text reservation (js/Date. start-date) (js/Date. end-date) date-locale)])

(defn- pending-choice [pending chosen date-locale]
  (let [all-ids (set (map :id pending))
        checkbox (fn [id checked? on-change label]
                   [:div.form-check
                    [:input.form-check-input {:type "checkbox"
                                              :id id
                                              :checked checked?
                                              :on-change on-change}]
                    [:label.form-check-label {:html-for id} label]])]
    [:div.mb-3
     [checkbox "cancel-all" (= chosen all-ids)
      #(dispatch [::toggle-all-to-cancel all-ids])
      [:span.fw-bold (t :cancellation-dialog/all)]]
     (doall
      (for [{:keys [id] :as reservation} pending]
        ^{:key id}
        [checkbox (str "cancel-" id) (contains? chosen id)
         #(dispatch [::toggle-to-cancel id])
         [pending-label reservation date-locale]]))]))

(defn cancellation-dialog []
  (fn [rental {:keys [pending partial?] :as cancellation} date-locale]
    (let [dialog-data @(subscribe [::cancellation-dialog-data])
          title (:title rental)
          purpose (:purpose rental)
          id (:id rental)
          choice? (next pending)
          pending-ids (set (map :id pending))
          chosen (if choice?
                   (set (filter pending-ids (:chosen dialog-data)))
                   pending-ids)]
      [:> UI/Components.Design.ConfirmDialog
       {:shown (some? dialog-data)
        :title (cancel-label cancellation)
        :onConfirm #(dispatch [::cancel-order id pending-ids])
        :confirmLabel (cancel-label cancellation)
        :confirmIsLoading (:is-saving? dialog-data)
        :confirmDisabled (empty? chosen)
        :dismissible true :closeLabel (t :!borrow.terms.close)
        :onDismiss #(dispatch [::close-cancellation-dialog])
        :onCancel #(dispatch [::close-cancellation-dialog])
        :cancelLabel (t :cancellation-dialog/cancel)}
       [:<>
        [:p.fw-bold title]
        [:p (when (not= title purpose) [:p.preserve-linebreaks purpose])]
        (cond
          choice? [:p (t :cancellation-dialog/choose-info)]
          partial? [:p (t :cancellation-dialog/pending-info)])
        (if choice?
          [pending-choice pending chosen date-locale]
          (when-let [reservation (first pending)]
            [:p [pending-label reservation date-locale]]))
        (when (some #(= "APPROVED" (:status %)) pending)
          [:p.small (t :cancellation-dialog/approved-info)])]])))

(defn view []
  (let [now (js/Date.)
        routing @(subscribe [:routing/routing])
        rental-id (get-in routing [:bidi-match :route-params :rental-id])
        rental @(subscribe [::data rental-id])
        reservations @(subscribe [::reservations rental-id])
        reservations-sorted @(subscribe [::reservations-sorted rental-id])
        errors @(subscribe [::errors rental-id])
        is-loading? (not (or rental errors))
        error403? (and (not is-loading?) (some #(= 403 (-> % :extensions :code)) errors))

        rental-title  (or (:title rental) (:purpose rental))

        cancellation (cancellation rental reservations-sorted)
        is-cancelable? (seq (:pending cancellation))
        is-repeatable? (seq reservations)
        contracts (map :node (get-in rental [:contracts :edges]))
        user-data @(subscribe [::current-user/user-data])
        current-profile-id @(subscribe [::current-profile-id])
        can-change-profile? @(subscribe [::can-change-profile?])
        rental-user-id (-> rental :user :id)
        date-locale @(subscribe [::translate/date-locale])
        text-locale @(subscribe [::translate/text-locale])]

    [:> UI/Components.Design.PageLayout.ContentContainer
     (cond

       is-loading?
       [:<>
        [:> UI/Components.Design.PageLayout.Header
         {:title (t :page-title)}]
        [ui/loading]]

       errors (if error403?
                [:> UI/Components.Design.PageLayout.Header
                 {:title (t :page-title)}
                 [:> UI/Components.Design.InfoMessage {:class "mt-2"} (t :message-403)]]
                [ui/error-view errors])

       :else
       [:<>
        [:> UI/Components.Design.PageLayout.Header
         {:title rental-title}

         [:h2 (rentals/rental-summary-text rental)]]

        [cancellation-dialog rental cancellation date-locale]

        [repeat-order/repeat-dialog rental reservations current-profile-id date-locale text-locale]
        [repeat-order/repeat-success-notification]

        [:div.d-grid.gap-5

         [:> UI/Components.Design.Section
          {:title (t :state) :collapsible false}

          [:div.d-grid.gap-3

           [status-summary rental false]

           (when (or is-cancelable? is-repeatable?)
             [:> UI/Components.Design.ActionButtonGroup
              (when is-cancelable?
                [:button.btn.btn-danger {:onClick #(dispatch [::open-cancellation-dialog rental-id])}
                 (cancel-label cancellation)])
              (when is-repeatable?
                [repeat-order/repeat-button rental])])]]

         (when (not-empty (:delegations user-data))
           [:> UI/Components.Design.Section
            {:title (t :user-or-delegation-section-title) :collapsible false}
            (if (or (nil? rental-user-id) (= rental-user-id (:id user-data)))
              [:div.fw-bold (:name user-data) (when can-change-profile? (t :!borrow.phrases.user-or-delegation-personal-postfix))]
              [:div.fw-bold (->> (:delegations user-data)
                                 (filter #(= rental-user-id (:id %)))
                                 first
                                 :name)])])

         (when-let [contact-details (-> rental :contact-details not-empty)]
           [:> UI/Components.Design.Section
            {:title (t :contact-details) :collapsible false}
            [:div.fw-bold contact-details]])

         [:> UI/Components.Design.Section
          {:title (t :purpose) :collapsible false}
          [:div.fw-bold.preserve-linebreaks (:purpose rental)]]

         [:> UI/Components.Design.Section
          {:title (t :items-section-title) :collapsible true}
          [:> UI/Components.Design.ListCard.Stack
           (doall
            (for [reservation reservations-sorted]
              [:<> {:key (:id reservation)}
               [reservation-card reservation
                now
                (some->> (:model reservation) :id
                         (routing/path-for ::routes/models-show :model-id))
                date-locale]]))]]

         [guests/guests-section rental reservations-sorted (today-iso) date-locale [::on-rental-changed]]

         (when (seq contracts)
           [:> UI/Components.Design.Section
            {:title (t :documents-section-title) :collapsible true}

            [:div.d-grid.gap-3
             (doall
              (for [contract contracts]
                ^{:key (:id contract)}
                [:<>
                 [:> UI/Components.Design.DownloadLink
                  {:href (:print-url contract)}
                  (t :!borrow.terms/contract) " " (:compact-id contract) " "
                  [:span (str "(" (ui/format-date :short (:created-at contract) text-locale) ")")]]]))]])]])]))

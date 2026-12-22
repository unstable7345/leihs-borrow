(ns leihs.borrow.features.shopping-cart.guests
  "The guests field of the order dialog: people invited to the Outlook event
  of each space of the order. While typing a name or an email it suggests
  people with a leihs account; an email can also be typed whole."
  (:require
   ["/borrow-ui" :as UI]
   [clojure.string :as string]
   [leihs.borrow.features.current-user.core :as current-user]
   [leihs.borrow.lib.re-frame :refer [dispatch reg-event-db reg-event-fx
                                      reg-sub subscribe]]
   [leihs.borrow.lib.translate :refer [set-default-translate-path t]]
   [re-graph.core :as re-graph]
   [reagent.core :as reagent]
   [shadow.resource :as rc]))

(set-default-translate-path :borrow.shopping-cart.confirm-dialog)

(def ^:private email-pattern #"[^\s@,;<>]+@[^\s@,;<>]+\.[^\s@,;<>]+")

(defn- same-email? [a b]
  (= (string/lower-case (:email a)) (string/lower-case (:email b))))

(reg-event-fx
 ::search
 (fn [{:keys [db]} [_ term]]
   (if (< (count term) 2)
     {:db (dissoc db ::candidates)}
     {:db (assoc-in db [::candidates :term] term)
      :dispatch [::re-graph/query
                 (rc/inline "leihs/borrow/features/shopping_cart/getGuestCandidates.gql")
                 {:searchTerm term
                  :userId (current-user/get-current-profile-id db)}
                 [::on-searched term]]})))

(reg-event-db
 ::on-searched
 (fn [db [_ term {:keys [data]}]]
   ;; Only the answer to the last search counts.
   (if (= term (get-in db [::candidates :term]))
     (assoc-in db [::candidates :results] (:guest-candidates data))
     db)))

(reg-event-db ::clear (fn [db _] (dissoc db ::candidates)))

(reg-sub ::candidates (fn [db _] (get-in db [::candidates :results])))

(defn guests-field
  "guests: a reagent atom with a vector of {:email :name}. text: optionally the
  atom for what is being typed, for a dialog that has to know what was left
  there."
  [_guests & [text]]
  (let [text (or text (reagent/atom ""))
        active (reagent/atom 0)
        open? (reagent/atom false)
        timer (atom nil)
        input (atom nil)]
    (fn [guests & _]
      (let [candidates (->> @(subscribe [::candidates])
                            (remove (fn [c] (some #(same-email? c %) @guests)))
                            vec)
            typed (string/trim @text)
            ;; From the field itself in the handlers: a key may come before
            ;; the render of the last letter typed.
            email-in (fn [e] (let [v (string/trim (-> e .-target .-value))]
                               (when (re-matches email-pattern v) v)))
            showing (when (and @open? (>= (count typed) 2)) candidates)
            add! (fn [guest]
                   (swap! guests (fn [gs] (if (some #(same-email? guest %) gs) gs (conj gs guest))))
                   (reset! text "")
                   ;; Also on the element: after fast typing reagent may
                   ;; keep what it had there.
                   (when-let [node @input] (set! (.-value node) ""))
                   (reset! open? false)
                   (dispatch [::clear]))
            remove! (fn [guest] (swap! guests (fn [gs] (filterv #(not (same-email? guest %)) gs))))]
        [:<>
         (when (seq @guests)
           [:ul.list-unstyled.d-flex.flex-wrap.gap-2.mb-2
            (for [{:keys [email name] :as guest} @guests]
              ^{:key email}
              [:li.d-inline-flex.align-items-center.gap-2.border.rounded-pill.ps-3.pe-2.py-1.bg-body-secondary
               {:title email}
               [:span (or name email)]
               [:button.btn-close {:type :button
                                   :style {:font-size "0.6rem"}
                                   :aria-label (str (t :guests-remove) " " (or name email))
                                   :on-click #(remove! guest)}]])])
         [:div.position-relative
          [:label {:htmlFor :guests, :class "visually-hidden"} (t :guests)]
          [:input.form-control
           {:type :text
            :name :guests
            :id :guests
            :ref #(reset! input %)
            :value @text
            :placeholder (t :guests-placeholder)
            :auto-complete "off"
            :role "combobox"
            :aria-autocomplete "list"
            :aria-expanded (boolean (seq showing))
            :aria-controls "guest-candidates"
            :on-change (fn [e]
                         (let [v (-> e .-target .-value)]
                           (reset! text v)
                           (reset! active 0)
                           (reset! open? true)
                           (js/clearTimeout @timer)
                           (reset! timer (js/setTimeout #(dispatch [::search (string/trim v)]) 250))))
            :on-key-down (fn [e]
                           (case (.-key e)
                             "ArrowDown" (do (.preventDefault e)
                                             (swap! active #(min (inc %) (max 0 (dec (count showing))))))
                             "ArrowUp" (do (.preventDefault e) (swap! active #(max 0 (dec %))))
                             "Escape" (when (seq showing)
                                        ;; Closes the suggestions, not the dialog.
                                        (.preventDefault e)
                                        (.stopPropagation e)
                                        (reset! open? false))
                             ("Enter" "," ";")
                             (cond
                               (seq showing) (do (.preventDefault e) (add! (get showing @active (first showing))))
                               (email-in e) (do (.preventDefault e) (add! {:email (email-in e)}))
                               ;; Enter in this field never sends the order.
                               (= "Enter" (.-key e)) (.preventDefault e)
                               :else nil)
                             nil))
            ;; An email typed whole counts even without Enter.
            :on-blur (fn [e]
                       (when-let [email (email-in e)] (add! {:email email}))
                       (reset! open? false))}]
          (when (seq showing)
            [:div.list-group.position-absolute.w-100.shadow
             {:id "guest-candidates"
              :role "listbox"
              :style {:z-index 1070 :max-height "16rem" :overflow-y "auto"}}
             (doall
              (for [[i {:keys [email name] :as candidate}] (map-indexed vector showing)]
                ^{:key email}
                [:button.list-group-item.list-group-item-action
                 {:type :button
                  :role "option"
                  :aria-selected (= i @active)
                  :class (when (= i @active) "active")
                  ;; mouse-down, not click: it comes before the blur of the input.
                  :on-mouse-down (fn [e] (.preventDefault e) (add! candidate))}
                 [:div (or name email)]
                 (when name [:small {:class (when-not (= i @active) "text-body-secondary")} email])]))])]
         [:> UI/Components.Design.InfoMessage {:class "mt-2"} (t :guests-hint)]]))))

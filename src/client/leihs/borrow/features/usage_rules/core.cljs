(ns leihs.borrow.features.usage-rules.core
  "Dialog with the usage rules (admin settings), shown on every page until the
  person accepts them. It is asked again on each visit: in a new tab or window,
  after signing in again and on another day, but not while moving between pages."
  (:require
   ["/borrow-ui" :as UI]
   [clojure.string :as string]
   [day8.re-frame.tracing :refer-macros [fn-traced]]
   [leihs.borrow.components :as ui]
   [leihs.borrow.features.current-user.core :as current-user]
   [leihs.borrow.lib.errors :as errors]
   [leihs.borrow.lib.re-frame :refer [dispatch reg-event-db reg-event-fx
                                      reg-sub subscribe]]
   [leihs.borrow.lib.translate :refer [t]]
   [re-frame.core :as rf]
   [re-graph.core :as re-graph]
   [reagent.core :as r]
   [shadow.resource :as rc]))

;; The acceptance of this visit. Not in `:ls`: that is emptied when switching
;; to a delegation.
(def storage-key "leihs-borrow-usage-rules-accepted")

(defn- visit [session-id rules]
  (pr-str [session-id (.toDateString (js/Date.)) rules]))

(defn- accepted? [session-id rules]
  (= (visit session-id rules) (.getItem js/sessionStorage storage-key)))

(rf/reg-fx
 ::remember
 (fn [[session-id rules]]
   (.setItem js/sessionStorage storage-key (visit session-id rules))))

(reg-event-fx
 ::accept
 (fn-traced [{:keys [db]} [_ rules]]
   {:db (assoc-in db [::data :is-saving?] true)
    :dispatch [::re-graph/mutate
               (rc/inline "leihs/borrow/features/usage_rules/acceptUsageRules.gql")
               {:rules rules}
               [::on-accept rules]]}))

(reg-event-fx
 ::on-accept
 (fn-traced [{:keys [db]} [_ rules {:keys [data errors]}]]
   (let [db (assoc-in db [::data :is-saving?] false)
         changed-rules (:accept-usage-rules data)]
     (cond
       errors {:db db :dispatch [::errors/add-many errors]}
       ; the text was changed while the dialog was open
       changed-rules {:db db :dispatch [::set-rules changed-rules]}
       :else {::remember [(get-in db [:ls ::current-user/data :session-id]) rules]
              :db db
              :dispatch [::set-rules nil]}))))

(reg-event-db
 ::set-rules
 (fn-traced [db [_ rules]]
   (assoc-in db [:ls ::current-user/data :usage-rules] rules)))

(reg-sub ::rules
         :<- [::current-user/data]
         (fn [{:keys [session-id usage-rules]} _]
           (when (and usage-rules (not (accepted? session-id usage-rules)))
             usage-rules)))

(reg-sub ::is-saving?
         (fn [db _] (get-in db [::data :is-saving?])))

(def bullet #"^[•*-]\s*(?=\S)")

(defn parse-rules
  "Plain text to blocks: lines starting with a bullet are lists, a line right
  before a list is its heading, any other line is a paragraph."
  [text]
  (let [lines (->> (string/split-lines text) (map string/trim) (remove string/blank?))
        bullet? #(boolean (re-find bullet %))]
    (->> (partition-by bullet? lines)
         (partition-all 2 1)
         (mapcat (fn [[group following]]
                   (cond
                     (bullet? (first group))
                     [[:list (map #(string/replace % bullet "") group)]]
                     following
                     (concat (map #(vector :paragraph %) (butlast group))
                             [[:heading (last group)]])
                     :else
                     (map #(vector :paragraph %) group)))))))

(defn- rules-text [rules]
  [:<>
   (doall
    (for [[idx [kind content]] (map-indexed vector (parse-rules rules))]
      (case kind
        :heading ^{:key idx} [:h2.fs-3.fw-bold.mb-2 {:class (when (pos? idx) "mt-4")} content]
        :list ^{:key idx} [:ul.ps-4.mb-3
                           (for [[i item] (map-indexed vector content)]
                             ^{:key i} [:li.mb-1 item])]
        ^{:key idx} [:p content])))])

(defn- dialog-content [_]
  (let [checked? (r/atom false)]
    (fn [rules]
      (let [is-saving? @(subscribe [::is-saving?])]
        [:<>
         [:> UI/Components.Design.ModalDialog.Body
          [rules-text rules]]
         [:> UI/Components.Design.ModalDialog.Footer
          [:div.w-100.d-flex.flex-wrap.align-items-center.justify-content-between.gap-3
           [:div.form-check.mb-0
            [:input.form-check-input
             {:type "checkbox"
              :id "usage-rules-accepted"
              :checked @checked?
              :on-change #(reset! checked? (-> % .-target .-checked))}]
            [:label.form-check-label {:html-for "usage-rules-accepted"}
             (t :borrow.usage-rules/confirmation)]]
           [:button.btn.btn-primary.ms-auto
            {:type "button"
             :disabled (or (not @checked?) is-saving?)
             :on-click #(dispatch [::accept rules])}
            (when is-saving? [:<> [ui/spinner] " "])
            (t :borrow.usage-rules/accept)]]]]))))

(defn dialog []
  (when-let [rules @(subscribe [::rules])]
    [:> UI/Components.Design.ModalDialog
     {:id "usage-rules"
      :title (t :borrow.usage-rules/title)
      :shown true
      :dismissible false}
     ^{:key rules} [dialog-content rules]]))

(ns leihs.borrow.resources.usage-rules
  "The usage rules (admin settings) that everyone accepts on each visit."
  (:require [honey.sql :refer [format] :rename {format sql-format}]
            [honey.sql.helpers :as sql]
            [next.jdbc :refer [execute!] :rename {execute! jdbc-execute!}]
            [next.jdbc.sql :refer [query] :rename {query jdbc-query}]))

(defn- current
  "The text of the rules, nil when there is none."
  [tx]
  (-> (sql/select :settings.usage_rules)
      (sql/from :settings)
      (sql/where [(keyword "~") :settings.usage_rules "\\S"])
      sql-format
      (->> (jdbc-query tx))
      first
      :usage_rules))

(defn get-current [{{tx :tx} :request} _ _]
  (current tx))

; NOTE: always the person who is signed in, also when acting for a delegation.
(defn accept
  "Records the first acceptance of `rules`, the text the person has read, and
  returns nil. If it was changed in the meantime nothing is recorded and the
  new text is returned."
  [{{tx :tx {user-id :id} :authenticated-entity} :request} {:keys [rules]} _]
  (let [current-rules (current tx)]
    (if (= rules current-rules)
      (do (-> (sql/insert-into :usage_rules_acceptances)
              (sql/values [{:user_id user-id :rules rules}])
              (sql/on-conflict)
              sql/do-nothing
              sql-format
              (->> (jdbc-execute! tx)))
          nil)
      current-rules)))

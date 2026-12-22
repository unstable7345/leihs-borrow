(ns leihs.borrow.resources.usage-rules
  "The usage rules (admin settings) that every person accepts once per text."
  (:require [honey.sql :refer [format] :rename {format sql-format}]
            [honey.sql.helpers :as sql]
            [next.jdbc :refer [execute!] :rename {execute! jdbc-execute!}]
            [next.jdbc.sql :refer [query] :rename {query jdbc-query}]))

(defn- pending
  "The text the user still has to accept, nil when there is none."
  [tx user-id]
  (-> (sql/select :settings.usage_rules)
      (sql/from :settings)
      (sql/where [(keyword "~") :settings.usage_rules "\\S"])
      (sql/where [:not
                  [:exists
                   (-> (sql/select 1)
                       (sql/from [:usage_rules_acceptances :ura])
                       (sql/where [:= :ura.user_id user-id])
                       (sql/where [:= :ura.rules :settings.usage_rules]))]])
      sql-format
      (->> (jdbc-query tx))
      first
      :usage_rules))

; NOTE: always the person who is signed in, also when acting for a delegation.
(defn to-accept [{{tx :tx {user-id :id} :authenticated-entity} :request} _ _]
  (pending tx user-id))

(defn accept
  "Records the acceptance of `rules`, the text the person has read. If it was
  changed in the meantime nothing is recorded and the new text is returned."
  [{{tx :tx {user-id :id} :authenticated-entity} :request} {:keys [rules]} _]
  (when (= rules (pending tx user-id))
    (-> (sql/insert-into :usage_rules_acceptances)
        (sql/values [{:user_id user-id :rules rules}])
        (sql/on-conflict)
        sql/do-nothing
        sql-format
        (->> (jdbc-execute! tx))))
  (pending tx user-id))

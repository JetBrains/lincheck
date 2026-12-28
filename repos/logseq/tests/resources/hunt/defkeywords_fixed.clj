;; Bug-hunt harness, not Logseq code.
;;
;; Test-only copy of logseq.common.defkeywords (deps/common/src/logseq/common/defkeywords.cljc @004026859c) whose
;; registry update is one atomic step: the keyword is recorded with `swap-vals!` on an atom, and the duplicate check
;; looks at the value that this very swap replaced. Sequentially it behaves exactly like the original (the entry is
;; re-pointed to the new file, then the macro throws when the old entry named another file).
(ns hunt.defkeywords-fixed)

(def ^:private *defined-kws (atom {}))

(defmacro defkeywords
  [& keyvals]
  (let [kws (take-nth 2 keyvals)
        current-meta (meta &form)]
    (doseq [kw kws]
      (let [[old _] (swap-vals! *defined-kws assoc kw current-meta)]
        (when-let [info (get old kw)]
          (when (not= (:file current-meta) (:file info))
            (throw (ex-info "keyword already defined somewhere else" {:kw kw :info info})))))))
  `(vector ~@keyvals))

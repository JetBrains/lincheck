;; Bug-hunt stub, not the real library. `app.common.data.macros` requires the ClojureScript analyzer API
;; (org.clojure/clojurescript) on the JVM, but calls `aapi/resolve` only in the ClojureScript branch of its
;; `export` macro (`macros.cljc:61`, taken when `(:ns &env)` is set, i.e. while compiling ClojureScript).
;; No JVM code path reaches it, so this stub only has to define the var.
(ns cljs.analyzer.api
  (:refer-clojure :exclude [resolve]))

(defn resolve
  [_env _sym]
  (throw (UnsupportedOperationException. "cljs.analyzer.api is stubbed in the bug-hunt harness")))

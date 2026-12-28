;; Bug-hunt harness, not penpot code.
;;
;; Ahead-of-time compilation of the Clojure code under test into out/classes (run once by PenpotAot.aot, after
;; hunt-compile). The model checkers look up the class that declares every static field the analysed code reads
;; with Class.forName from the application class loader; the classes that Clojure compiles at run time live in
;; its DynamicClassLoader, so that lookup fails (ClassNotFoundException, see RESULT.md, tool gaps). AOT-compiled
;; classes are found on the classpath and defined by the application class loader.
;;
;; `app.jobs` cannot be loaded as a whole outside a running backend: its `ns` form pulls in the database pool,
;; Redis, the message bus, the metrics registry and the worker. Its HEARTBEAT / PROGRESS section
;; (backend/src/app/jobs.clj:822-872, the throttle state and `should-write?`) only needs `clojure.core` and
;; `app.common.time`. `jobs-section-source` builds a namespace source whose line 1 is a minimal `ns` form
;; requiring `app.common.time` under the file's own alias `ct`, followed by blank lines and then lines 822-872
;; of an unmodified copy of the file, verbatim and at their original line numbers.
(ns hunt.penpot-forms
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   (clojure.lang Compiler LineNumberingPushbackReader)
   (java.io StringReader)))

(def ^:private jobs-resource "penpot-forms/app/jobs.clj")
(def ^:private jobs-ns-form "(ns app.jobs (:require [app.common.time :as ct]))")
(def ^:private jobs-from 822)
(def ^:private jobs-to 872)
(def ^:private jobs-defs
  '[heartbeat-interval progress-interval prune-threshold prune-window heartbeats progresses *job-id* should-write?])

(defn jobs-section-source
  []
  (let [lines (str/split-lines (slurp (io/resource jobs-resource)))]
    (str jobs-ns-form
         (apply str (repeat (dec jobs-from) "\n"))
         (str/join "\n" (subvec lines (dec jobs-from) jobs-to))
         "\n")))

(defn- top-level-forms
  "[line name] of every top-level form of `source`."
  [source]
  (let [rdr (LineNumberingPushbackReader. (StringReader. source))]
    (loop [forms []]
      (let [form (read {:eof ::eof} rdr)]
        (if (= ::eof form)
          forms
          (recur (conj forms [(:line (meta form)) (second form)])))))))

(defn aot!
  "Compiles the namespaces under test, and everything they load, into `compile-path`.
  Returns [line name] of the top-level forms of the compiled app.jobs source."
  [compile-path]
  (let [source (jobs-section-source)
        forms  (top-level-forms source)]
    (when-not (= (cons 'app.jobs jobs-defs) (map second forms))
      (throw (ex-info "unexpected forms in the app.jobs section" {:forms forms})))
    (binding [*compile-path*  compile-path
              *compile-files* true]
      (require 'app.common.types.objects-map 'app.util.pointer-map)
      (Compiler/compile (StringReader. source) "app/jobs.clj" "jobs.clj"))
    forms))

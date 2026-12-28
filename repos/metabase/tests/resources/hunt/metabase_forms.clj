;; Bug-hunt harness, not Metabase code.
;;
;; Ahead-of-time compilation of the Metabase code under test into out/classes (run once by MetabaseAot.aot, after
;; hunt-compile). The model checkers look up the class that declares every static field the analysed code reads with
;; Class.forName from the application class loader; classes that Clojure compiles at run time live in its
;; DynamicClassLoader, so that lookup fails with ClassNotFoundException (found by the penpot agent of this run).
;; AOT-compiled classes are found on the classpath and defined by the application class loader.
;;
;; The upstream files are unmodified copies under metabase-src/ (metabase/metabase @94ab3cde, src/...). They are not
;; at their namespace paths on the classpath, so at test time `require` finds only the AOT classes.
;;
;; Four namespaces are compiled whole. Two cannot be loaded as a whole outside a running Metabase, because their `ns`
;; forms pull in the application database, settings, logging, analytics and the HTTP stack; for them a section of the
;; unmodified file is compiled: line 1 is a minimal `ns` form that requires only what the section uses, under the
;; file's own aliases, followed by blank lines and then the section's lines, verbatim and at their original line
;; numbers, so that stack traces and Lincheck reports point at the upstream lines.
(ns hunt.metabase-forms
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   (clojure.lang Compiler LineNumberingPushbackReader)
   (java.io StringReader)))

(def ^:private src-root "metabase-src/")

(defn- source [path]
  (slurp (io/resource (str src-root path))))

(def whole-namespaces
  "Compiled from the whole file, in dependency order."
  ["metabase/util/performance.cljc"
   "metabase/types/coercion_hierarchies.cljc"
   "metabase/util/log/throttle.cljc"
   "metabase/global_system/mutable_component.clj"])

(def sections
  "[path ns-form first-line last-line]. The `ns` forms keep the requires and imports the section uses."
  [["metabase/global_system/system.clj"
    (str "(ns metabase.global-system.system"
         " (:require [clojure.pprint :as pprint] [metabase.global-system.mutable-component :as mc])"
         " (:import (clojure.lang IDeref) (java.io Writer) (java.util.concurrent ConcurrentHashMap)"
         " (java.util.function Function)))")
    25 294]
   ["metabase/notification/send.clj"
    "(ns metabase.notification.send (:require [java-time.api :as t]) (:import (org.quartz CronExpression)))"
    316 455]])

(defn section-source
  "The source compiled for a section: `ns-form` on line 1, then lines `from`..`to` of the file at their own numbers."
  [path ns-form from to]
  (let [lines (str/split-lines (source path))]
    (str ns-form
         (apply str (repeat (dec from) "\n"))
         (str/join "\n" (subvec lines (dec from) to))
         "\n")))

(defn- top-level-forms
  "[line head name] of every top-level form of `src`, read as Clojure (reader conditionals allowed)."
  [src]
  (let [rdr (LineNumberingPushbackReader. (StringReader. src))]
    (loop [forms []]
      (let [form (read {:eof ::eof :read-cond :allow} rdr)]
        (if (= ::eof form)
          forms
          (recur (conj forms [(:line (meta form)) (first form) (when (seq? form) (second form))])))))))

(defn- compile-source! [src path]
  (Compiler/compile (StringReader. src) path (last (str/split path #"/"))))

(defn aot!
  "Compiles the code under test, and every namespace it loads from source, into `compile-path`.
  Returns the top-level forms of the two sections, so the run log records exactly what was compiled."
  [compile-path]
  (binding [*compile-path*  compile-path
            *compile-files* true]
    (doseq [path whole-namespaces]
      (compile-source! (source path) path))
    (into {}
          (for [[path ns-form from to] sections]
            (let [src (section-source path ns-form from to)]
              (compile-source! src path)
              [path (mapv (fn [[line head nm]] [line head nm]) (top-level-forms src))])))))

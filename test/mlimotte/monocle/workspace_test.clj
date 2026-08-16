(ns mlimotte.monocle.workspace-test
  "The workspace registry: canonical identity for submitted AND stored paths,
   the list a request may name, and the write path's durability."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.workspace :as workspace])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(defn- temp-workspace!
  "A fresh temp directory containing .beads/ — a valid Beads workspace."
  []
  (let [dir (str (Files/createTempDirectory "monocle-ws-test" (make-array FileAttribute 0)))]
    (.mkdirs (io/file dir ".beads"))
    dir))

(deftest expand-home-expands-tilde
  (let [home (System/getProperty "user.home")]
    (is (= home (workspace/expand-home "~")))
    (is (= (str home "/x") (workspace/expand-home "~/x")))
    (is (= "/no/tilde" (workspace/expand-home "/no/tilde")))))

(deftest equivalent-spellings-canonicalize-to-one-path
  (let [dir       (temp-workspace!)
        canonical (workspace/canonicalize dir)
        link      (str dir "-link")]
    (Files/createSymbolicLink (.toPath (io/file link)) (.toPath (io/file dir))
                              (make-array FileAttribute 0))
    (try
      (is (= canonical (workspace/canonicalize (str dir "/"))) "trailing slash")
      (is (= canonical (workspace/canonicalize link)) "symlink resolves")
      (is (= canonical (workspace/canonicalize (str dir "/./."))) "relative segments")
      (finally (Files/delete (.toPath (io/file link)))))))

(deftest validation-order-first-failure-wins
  (let [dir  (temp-workspace!)
        file (str dir "/afile.txt")]
    (spit file "x")
    (is (= :blank (:check (workspace/validate-submission [] "  "))))
    (is (= :exists (:check (workspace/validate-submission [] "/does/not/exist"))))
    (is (= :directory (:check (workspace/validate-submission [] file))))
    (is (= :beads (:check (workspace/validate-submission [] "/tmp")))
        "/tmp exists but holds no .beads/")
    (let [canonical (workspace/canonicalize dir)
          dup       (workspace/validate-submission [{:path canonical :label "L"}] dir)]
      (is (= :duplicate (:check dup)))
      (is (= "L" (get-in dup [:existing :label]))
          "the message names the EXISTING entry's label"))
    (let [ok (workspace/validate-submission [] dir)]
      (is (:ok? ok))
      (is (= (workspace/canonicalize dir) (:path ok))))))

(deftest malformed-registry-reported-and-untouched
  (let [f (str (temp-workspace!) "/monocle.json")]
    (spit f "not json{")
    (let [before (slurp f)
          reg    (workspace/read-config {:file f :default-workspace "/tmp"})]
      (is (:error reg) "the failure is reported")
      (is (= before (slurp f)) "the file is byte-identical")
      (testing "and the write path refuses to overwrite it"
        (let [res (workspace/add-workspace! {:file f :default-workspace "/tmp"}
                                            (temp-workspace!))]
          (is (not (:ok? res)))
          (is (= :config (:check res)))
          (is (= before (slurp f))))))))

(deftest missing-registry-yields-launch-dir-and-no-file
  (let [dir (temp-workspace!)
        f   (str dir "/absent.json")
        reg (workspace/read-config {:file f :default-workspace dir})]
    (is (= [(workspace/canonicalize dir)] (map :path (:workspaces reg))))
    (is (not (.exists (io/file f))) "reading never creates the file")))

(def ^:private no-launch-dir
  "A :default-workspace that is not a Beads workspace, so the launch-directory
   fallback contributes nothing to the assertions."
  "/nonexistent/monocle-test-launch")

(deftest stored-paths-are-canonicalized-on-read
  ;; The file is user-owned and hand-edited, so its spellings must resolve the
  ;; same way a submitted path does: otherwise `~/x` is permanently
  ;; "(unreachable)", never matches a ?ws param, and can be registered twice.
  (let [dir (temp-workspace!)
        f   (str dir "/reg.json")]
    (spit f (json/generate-string
             {:version 1 :workspaces [{:path (str dir "/./") :label "sloppy"}
                                      {:path "   " :label "blank"}]}))
    (let [{:keys [workspaces]} (workspace/read-config {:file f :default-workspace no-launch-dir})]
      (is (= [(workspace/canonicalize dir)] (map :path workspaces))
          "equivalent spellings resolve; a blank entry is dropped")
      (is (:reachable? (first workspaces))
          "and it is reachable, not judged against the raw string"))
    (testing "so re-adding the same directory is a duplicate, not a second row (FR-017)"
      (let [res (workspace/add-workspace! {:file f :default-workspace no-launch-dir} dir)]
        (is (:ok? res))
        (is (false? (:added? res)))))
    (testing "an unresolvable entry is kept as written and reported unreachable"
      (spit f (json/generate-string {:version 1 :workspaces [{:path "/nonexistent/gone"}]}))
      (let [w (first (:workspaces (workspace/read-config {:file f :default-workspace no-launch-dir})))]
        (is (= "/nonexistent/gone" (:path w)))
        (is (false? (:reachable? w)))))))

(deftest the-launch-workspace-is-selectable-when-unregistered
  ;; The selector offers it (FR-011), so ?ws, the session cookie, and the select
  ;; POST must all accept it — an option that cannot be chosen leaves the nav,
  ;; the address, and the grid disagreeing.
  (let [launch     (temp-workspace!)
        registered (temp-workspace!)
        f          (str registered "/reg.json")]
    (spit f (json/generate-string
             {:version 1 :workspaces [{:path (workspace/canonicalize registered) :label "r"}]}))
    (let [cfg {:file f :default-workspace launch}
          sel (workspace/selectable cfg (workspace/read-config cfg))]
      (is (= #{(workspace/canonicalize registered) (workspace/canonicalize launch)}
             (set (map :path sel))))
      (is (some? (workspace/find-workspace sel (workspace/canonicalize launch)))
          "so a ?ws or select POST naming it resolves"))
    (testing "and it is not listed twice once registered"
      (let [cfg {:file f :default-workspace registered}]
        (is (= 1 (count (workspace/selectable cfg (workspace/read-config cfg)))))))))

(deftest concurrent-adds-keep-every-workspace
  ;; The read-modify-write is serialized: two adds that both read N entries and
  ;; both write N+1 would lose one (a double-clicked dialog is enough).
  (let [f    (str (temp-workspace!) "/reg.json")
        dirs (vec (repeatedly 8 temp-workspace!))]
    (->> dirs
         (mapv #(future (workspace/add-workspace! {:file f :default-workspace no-launch-dir} %)))
         (run! deref))
    (is (= (set (map workspace/canonicalize dirs))
           (set (map :path (:workspaces (workspace/read-config
                                         {:file f :default-workspace no-launch-dir})))))
        "every add survived")))

(deftest add-workspace-appends-and-preserves-order
  (let [dir1 (temp-workspace!)
        dir2 (temp-workspace!)
        f    (str dir1 "/reg.json")]
    (spit f (json/generate-string {:version 1
                                   :workspaces [{:path (workspace/canonicalize dir1)
                                                 :label "one"}]}))
    (let [res   (workspace/add-workspace! {:file f :default-workspace dir1} dir2)
          after (json/parse-string (slurp f) true)]
      (is (:added? res))
      (is (= ["one" (workspace/default-label (workspace/canonicalize dir2))]
             (map :label (:workspaces after)))
          "order preserved, new entry appended")
      (is (= 1 (:version after)))
      (testing "re-adding is a duplicate, not a second row"
        (let [again (workspace/add-workspace! {:file f :default-workspace dir1} dir2)]
          (is (false? (:added? again)))
          (is (= (slurp f) (json/generate-string after {:pretty true}))
              "file unchanged by the duplicate"))))))

(deftest adding-a-workspace-preserves-the-rest-of-the-config-file
  ;; The file is the USER'S config, not Monocle's private store: it also holds
  ;; settings this code only ever reads. Rebuilding it from {:version
  ;; :workspaces} erased every one of them on the next add, and the loss looked
  ;; like the setting had never worked.
  (let [dir1 (temp-workspace!)
        dir2 (temp-workspace!)
        f    (str dir1 "/reg.json")]
    (spit f (json/generate-string
             {:version      1
              :workspaces   [{:path (workspace/canonicalize dir1) :label "one"}]
              :pinnedLabels [{:name "polish" :color "#f5c542"}]
              :somethingElse {:a 1}}))
    (is (:added? (workspace/add-workspace! {:file f :default-workspace dir1} dir2)))
    (let [after (json/parse-string (slurp f) true)]
      (is (= [{:name "polish" :color "#f5c542"}] (:pinnedLabels after))
          "the setting survived an unrelated action")
      (is (= {:a 1} (:somethingElse after))
          "and so does a key this version has never heard of")
      (is (= 2 (count (:workspaces after))) "while the add still happened"))))

(deftest pinned-labels-are-read-off-the-same-parse-as-the-workspaces
  (let [dir (temp-workspace!)
        f   (str dir "/reg.json")]
    (spit f (json/generate-string
             {:version 1 :workspaces [] :pinnedLabels ["polish"]}))
    (is (= ["polish"] (:pinned-labels (workspace/read-config
                                       {:file f :default-workspace no-launch-dir})))
        "returned RAW — validation belongs with the code that renders a pill")
    (testing "the hyphenated spelling is accepted too"
      (spit f (json/generate-string {:version 1 :workspaces [] :pinned-labels ["p"]}))
      (is (= ["p"] (:pinned-labels (workspace/read-config
                                    {:file f :default-workspace no-launch-dir})))))
    (testing "and a file with neither key is simply nil"
      (spit f (json/generate-string {:version 1 :workspaces []}))
      (is (nil? (:pinned-labels (workspace/read-config
                                 {:file f :default-workspace no-launch-dir})))))))

(deftest the-theme-rides-on-the-same-parse-too
  (let [dir (temp-workspace!)
        f   (str dir "/reg.json")]
    (spit f (json/generate-string {:version 1 :workspaces [] :theme "dark"}))
    (is (= "dark" (:theme (workspace/read-config
                           {:file f :default-workspace no-launch-dir})))
        "RAW — web/theme decides what a theme may be")
    (testing "an unusable value still arrives untouched; the gate is downstream"
      (spit f (json/generate-string {:version 1 :workspaces [] :theme "neon"}))
      (is (= "neon" (:theme (workspace/read-config
                             {:file f :default-workspace no-launch-dir})))))
    (testing "and an unconfigured file is simply nil"
      (spit f (json/generate-string {:version 1 :workspaces []}))
      (is (nil? (:theme (workspace/read-config
                         {:file f :default-workspace no-launch-dir})))))))

(ns mlimotte.monocle.workspace-test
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
          reg    (workspace/read-registry {:file f :default-workspace "/tmp"})]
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
        reg (workspace/read-registry {:file f :default-workspace dir})]
    (is (= [(workspace/canonicalize dir)] (map :path (:workspaces reg))))
    (is (not (.exists (io/file f))) "reading never creates the file")))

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

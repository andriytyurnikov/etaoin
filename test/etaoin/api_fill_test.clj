(ns etaoin.api-fill-test
  "Fill fns against a page whose fields swallow keystrokes, as browser AutoFill can
  (https://github.com/clj-commons/etaoin/issues/646), or change what is typed."
  (:require
   [clojure.test :refer [deftest is testing use-fixtures]]
   [etaoin.api :as e]
   [etaoin.api-test :as api-test]
   [etaoin.test-report]))

(use-fixtures :once api-test/test-server)
(use-fixtures :each api-test/fixture-browsers)

(defn- open-page []
  (e/go api-test/*driver* (api-test/test-server-url "fill-interference.html"))
  (e/wait-visible api-test/*driver* {:id :fi-end}))

(defn- value [q] (e/get-element-value api-test/*driver* q))

(deftest a-swallowed-keystroke-is-typed-again
  (testing "fill"
    (open-page)
    (e/fill api-test/*driver* :fi-drop-once "etaoin")
    (is (= "etaoin" (value :fi-drop-once))))
  (testing "fill-active"
    (open-page)
    ;; focus by script: Safari drops clicks (https://github.com/clj-commons/etaoin/issues/683)
    (e/js-execute api-test/*driver* "document.getElementById('fi-drop-once').focus()")
    (e/fill-active api-test/*driver* "etaoin")
    (is (= "etaoin" (value :fi-drop-once))))
  (testing "fill-human"
    (open-page)
    (e/fill-human api-test/*driver* :fi-drop-once "etaoin" {:mistake-prob 0 :pause-max 0.01})
    (is (= "etaoin" (value :fi-drop-once)))))

(deftest robust-fill-false-leaves-a-swallowed-keystroke-out
  (open-page)
  (e/fill (assoc api-test/*driver* :robust-fill false) :fi-drop-once "etaoin")
  (is (= "etoin" (value :fi-drop-once)) "the stand-in swallows the third character"))

(deftest a-page-that-changes-typed-text-keeps-its-value
  (open-page)
  (e/fill api-test/*driver* :fi-upper "etaoin")
  (is (= "ETAOIN" (value :fi-upper))))

(deftest a-field-replaced-while-typing-does-not-fail-the-fill
  (open-page)
  (is (some? (e/fill api-test/*driver* :fi-vanish "etaoin"))))

(deftest keystrokes-that-keep-going-missing-throw
  (open-page)
  (let [ex (try (e/fill api-test/*driver* :fi-drop-on "etaoin") nil
                (catch Exception ex ex))]
    (is (= {:type :etaoin/keystrokes-lost :tries 3 :expected-length 6}
           (select-keys (ex-data ex) [:type :tries :expected-length])))))

(deftest clean-fills-append-as-before
  (open-page)
  (e/fill api-test/*driver* :fi-plain "foo")
  (e/fill api-test/*driver* :fi-plain "bar" 1 \space)
  (is (= "foobar1 " (value :fi-plain))))

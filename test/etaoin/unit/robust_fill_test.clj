(ns etaoin.unit.robust-fill-test
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [etaoin.api :as e]
   [etaoin.keys :as k]
   [etaoin.test-report]))

(def ^:private swallowed #'etaoin.api/swallowed-keystrokes)

(defn- kd [key & [prevented]] ["keydown" key (boolean prevented)])
(def ^:private bi ["beforeinput" "insertText" false])
(def ^:private in ["input" "insertText" false])

(deftest keystroke-accounting
  (testing "every keystroke followed by input is delivered"
    (is (= [] (swallowed [(kd "e") bi in (kd "t") bi in]))))
  (testing "a keydown nothing prevented, with no input after it, was swallowed"
    (is (= [1] (swallowed [(kd "e") bi in (kd "t") (kd "a") bi in]))))
  (testing "a page that rejects a keystroke, on keydown or beforeinput, did not lose it"
    (is (= [] (swallowed [(kd "e" :prevented) (kd "t") ["beforeinput" "insertText" true]]))))
  (testing "keys that do not edit text are not counted, and do not shift positions"
    (is (= [0] (swallowed [(kd "Shift") (kd "A") (kd "b") bi in]))))
  (testing "a swallowed Backspace counts"
    (is (= [1] (swallowed [(kd "x") bi in (kd "Backspace")]))))
  (testing "input with no keydown before it is ignored"
    (is (= [] (swallowed [in (kd "e") in])))))

(defn- field
  "A stand-in text field holding `initial`. `swallow?` gets the send number and the
  position of a key in it, and says whether the field swallows that key; `transform`
  is applied to the value after each delivered key, like an input mask. `opts` can
  make the checks unable to run or the element uncheckable."
  [initial swallow? & [{:keys [transform watch recorded]
                        :or   {transform identity}}]]
  (let [value     (atom initial)
        recording (atom nil)
        sends     (atom [])
        watches   (atom 0)
        watch-js  @#'etaoin.api/watch-keystrokes-js]
    {:value value :sends sends :watches watches
     :redefs
     {#'etaoin.api/send-keys-el
      (fn [_driver _el text]
        (swap! sends conj text)
        (doseq [[i key] (map-indexed vector (map str (str/replace text (str k/backspace) "\b")))]
          (let [key (if (= "\b" key) "Backspace" key)]
            (when @recording (swap! recording conj (kd key)))
            (when-not (swallow? (count @sends) i)
              (swap! value #(transform (if (= "Backspace" key) (subs % 0 (max 0 (dec (count %)))) (str % key))))
              (when @recording (swap! recording conj in)))))
        {})
      #'e/js-execute
      (fn [_driver script & _]
        (if (= watch-js script)
          (do (swap! watches inc)
              (if watch (watch @value) (do (reset! recording []) [@value -1])))
          (let [r @recording]
            (reset! recording nil)
            (if recorded (recorded) (when r [@value r])))))
      #'e/click-el (fn [_driver _el])}}))

(def ^:private driver {:type :safari :session "s"})
(def ^:private never (constantly false))

(deftest a-swallowed-keystroke-is-put-back-with-the-keyboard
  (let [{:keys [redefs value sends]} (field "pre-" (fn [send i] (and (= 1 send) (= 1 i))))]
    (with-redefs-fn redefs #(e/fill-el driver "el" "etaoin"))
    (is (= ["etaoin" (str (str/join (repeat 4 k/backspace)) "taoin")] @sends)
        "Backspace to the missing t, then type on; the old value is left alone")
    (is (= "pre-etaoin" @value))))

(deftest robust-fill-false-switches-it-off
  (let [{:keys [redefs value sends watches]} (field "" (fn [_ i] (= 1 i)))]
    (with-redefs-fn redefs #(e/fill-el (assoc driver :robust-fill false) "el" "etaoin"))
    (is (= ["etaoin"] @sends))
    (is (zero? @watches))
    (is (= "eaoin" @value))))

(deftest a-clean-fill-is-sent-once
  (let [{:keys [redefs value sends]} (field "pre-" never)]
    (with-redefs-fn redefs #(e/fill-el driver "el" "etaoin"))
    (is (= ["etaoin"] @sends))
    (is (= "pre-etaoin" @value))))

(deftest a-page-that-changes-typed-text-is-not-retyped
  (let [{:keys [redefs value sends]} (field "" never {:transform str/upper-case})]
    (with-redefs-fn redefs #(e/fill-el driver "el" "etaoin"))
    (is (= ["etaoin"] @sends) "its input events show every keystroke arrived")
    (is (= "ETAOIN" @value))))

(deftest a-swallowed-keystroke-in-a-masked-field-is-put-back
  (let [{:keys [redefs value sends]} (field "" (fn [send i] (and (= 1 send) (= 1 i)))
                                            {:transform str/upper-case})]
    (with-redefs-fn redefs #(e/fill-el driver "el" "etaoin"))
    (is (= 2 (count @sends)))
    (is (= "ETAOIN" @value))))

(deftest keystrokes-that-keep-going-missing-throw-without-the-text
  (let [{:keys [redefs sends]} (field "" (fn [_ i] (= 1 i)))
        ex (try (with-redefs-fn redefs #(e/fill-el driver "el" "s3cret-value")) nil
                (catch Exception ex ex))]
    (is (= 3 (count @sends)))
    (is (= {:type :etaoin/keystrokes-lost :tries 3 :lost 1 :expected-length 12}
           (select-keys (ex-data ex) [:type :tries :lost :expected-length])))
    (is (not (str/includes? (pr-str (ex-data ex)) "s3cret")) "the typed text may be a secret")))

(deftest a-check-that-cannot-run-never-fails-the-fill
  (testing "starting to record fails"
    (let [{:keys [redefs sends]} (field "" (fn [_ i] (= 1 i)) {:watch (fn [_] (throw (ex-info "no such element" {})))})]
      (with-redefs-fn redefs #(e/fill-el driver "el" "etaoin"))
      (is (= 1 (count @sends)))))
  (testing "reading what was recorded fails, say because typing replaced the element"
    (let [{:keys [redefs sends]} (field "" (fn [_ i] (= 1 i)) {:recorded (fn [] (throw (ex-info "stale element" {})))})]
      (with-redefs-fn redefs #(e/fill-el driver "el" "etaoin"))
      (is (= 1 (count @sends))))))

(deftest text-and-elements-that-cannot-be-checked-are-left-alone
  (doseq [[desc text opts] [["special keys" ["etaoin" k/enter] {}]
                            ["line breaks" ["line one\nline two"] {}]
                            ["elements that are not text fields, or are read-only" ["etaoin"] {:watch (constantly nil)}]
                            ["text longer than the element's maxlength" ["etaoin"] {:watch (fn [v] [v 3])}]]]
    (testing desc
      (let [{:keys [redefs sends]} (field "" (fn [_ i] (= 1 i)) opts)]
        (with-redefs-fn redefs #(apply e/fill-el driver "el" text))
        (is (= 1 (count @sends)))))))

(deftest fill-human-records-the-whole-run-and-repairs-at-the-end
  (let [{:keys [redefs value sends watches]} (field "" (fn [send _] (= 3 send)))]
    (with-redefs-fn redefs #(e/fill-human-el driver "el" "etaoin" {:mistake-prob 0 :pause-max 0}))
    (is (= 2 @watches) "once for the run, once for the repair; not once per keystroke")
    (is (= (conj (mapv str "etaoin") (str (str/join (repeat 3 k/backspace)) "aoin")) @sends))
    (is (= "etaoin" @value))))

(deftest boot-driver-keeps-the-robust-fill-option
  (is (false? (:robust-fill (#'etaoin.api/-create-driver :chrome {:robust-fill false}))))
  (is (not (contains? (#'etaoin.api/-create-driver :chrome {}) :robust-fill)) "the default lives in the fill fns"))

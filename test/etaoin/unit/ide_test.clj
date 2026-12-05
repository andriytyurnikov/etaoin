(ns etaoin.unit.ide-test
  (:require
   [clojure.test :as t :refer [deftest is testing]]
   [etaoin.api :as e]
   [etaoin.ide.flow :as flow]
   [etaoin.ide.impl.api :as ide-api]
   [etaoin.ide.main :as main]
   [etaoin.impl.util :as util]
   [etaoin.keys :as k]
   [etaoin.test-report])
  (:import [clojure.lang ExceptionInfo]))

(defn- run [command & [opt]]
  (ide-api/run-command ::driver command opt))

(defn- report-types
  "Returns the types of the clojure.test reports that calling `f` makes,
  without counting them in the current test run."
  [f]
  (let [reports (atom [])]
    (binding [t/report #(swap! reports conj (:type %))]
      (f))
    @reports))

(deftest verify-reports-to-clojure-test
  (let [vars (atom {:myVar 1})]
    (is (= [:pass] (report-types #(run {:command :verify :target "myVar" :value "1"}
                                       {:vars vars}))))
    (is (= [:fail] (report-types #(run {:command :verify :target "myVar" :value "2"}
                                       {:vars vars}))))))

(deftest verify-value-commands-report-to-clojure-test
  (with-redefs [e/get-element-value (fn [_driver _q] "usa")]
    (doseq [command [:verifyValue :verifySelectedValue]]
      (testing command
        (is (= [:pass] (report-types #(run {:command command :target "id=c" :value "usa"}))))
        (is (= [:fail] (report-types #(run {:command command :target "id=c" :value "fr"}))))))))

(deftest submit-sends-enter-to-the-first-input-of-the-form
  (let [calls (atom [])]
    (with-redefs [e/query   (fn [driver & qs]
                              (swap! calls conj [:query driver qs])
                              ::input)
                  e/fill-el (fn [driver el & text]
                              (swap! calls conj [:fill-el driver el text]))]
      (run {:command :submit :target "id=form"})
      (is (= [[:query ::driver [(ide-api/make-query "id=form") {:tag :input}]]
              [:fill-el ::driver ::input [k/enter]]]
             @calls)))))

(deftest store-attribute-splits-the-target-at-the-last-at-sign
  (let [calls (atom [])
        vars  (atom {})]
    (with-redefs [e/get-element-attr (fn [_driver q attr]
                                       (swap! calls conj [q attr])
                                       "bar")]
      (run {:command :storeAttribute :target "xpath=//input[@id='x']@data-bar" :value "v"}
           {:vars vars}))
    (is (= [[{:xpath "//input[@id='x']"} "data-bar"]] @calls))
    (is (= {:v "bar"} @vars))
    (is (thrown-with-msg? ExceptionInfo #"locator@attribute-name"
                          (run {:command :storeAttribute :target "id=x" :value "v"}
                               {:vars vars})))))

(deftest numpad-8-keys-send-numpad-8
  (is (= (str k/num-8) (ide-api/gen-send-key-input "${KEY_N8}")))
  (is (= (str k/num-8) (ide-api/gen-send-key-input "${KEY_NUMPAD8}"))))

(deftest var-values-are-inserted-as-is
  (let [vars {:v "it's \"$1\" \\ ok"}]
    (is (= "say it's \"$1\" \\ ok" (ide-api/fill-str-with-vars "say ${v}" vars)))
    (is (= "return \"it's \\\"$1\\\" \\\\ ok\";" (ide-api/gen-script-arguments "return ${v};" vars)))))

(deftest vars-are-replaced-in-one-pass
  (is (= "${b} x" (ide-api/fill-str-with-vars "${a} ${b}" {:a "${b}" :b "x"})))
  (is (= "${unknown}" (ide-api/fill-str-with-vars "${unknown}" {:a "x"}))))

(deftest attribute-locators-quote-the-value
  (is (= {:css "[id=\"simple-input\"]"} (ide-api/make-query "id=simple-input")))
  (is (= {:css "[id=\"1st\"]"} (ide-api/make-query "id=1st")))
  (is (= {:css "[name=\"user[email]\"]"} (ide-api/make-query "name=user[email]")))
  (is (= {:css "[name=\"say \\\"hi\\\" \\\\o/\"]"} (ide-api/make-query "name=say \"hi\" \\o/")))
  (is (= {:css "[data-x=\"a=b\"]"} (ide-api/make-query "data-x=a=b")))
  (is (= {:css "[disabled]"} (ide-api/make-query "disabled"))))

(deftest cli-exits-with-1-when-a-verify-fails
  (doseq [[verified exit-code] [[true nil] [false 1]]]
    (testing (str "verified " verified)
      (let [exit (atom nil)]
        (with-redefs [e/boot-driver       (fn [& _] ::driver)
                      e/quit              (fn [& _])
                      flow/run-ide-script (fn [_driver _source _opt]
                                            (is verified "a verify command"))
                      util/exit           (fn [code & _] (reset! exit code))]
          ;; a failing verify prints its report to *test-out*
          (binding [t/*test-out* (java.io.StringWriter.)]
            (main/-main "--resource" "ide/test.side")))
        (is (= exit-code @exit))))))

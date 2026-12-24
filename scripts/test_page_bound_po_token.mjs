// Runs the script PageBoundPoTokenMinter sends to the page: node --test scripts/test_page_bound_po_token.mjs
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { setImmediate } from "node:timers/promises";
import { test } from "node:test";
import { createContext, runInContext } from "node:vm";

const source = readFileSync(new URL(
    "../src/commonMain/kotlin/com/metrolist/innertubex/extraction/potoken/PageBoundPoTokenMinter.kt",
    import.meta.url,
), "utf8");
const template = source.slice(source.indexOf("internal fun promiseScript(")).match(/"""([\s\S]*?)"""/)[1];
const script = template
    .replace("$resultName", "result_")
    .replace("$setup", "")
    .replace("$promise", "obtainPoToken()")
    .replace("$onValue", 'Array.from(value).join(",")');

for (const outcome of ["success", "error"]) {
    for (const finishNewFirst of [false, true]) {
        test(`late ${outcome} cannot overwrite a newer request (new first: ${finishNewFirst})`, async () => {
            const pending = [];
            const page = createContext({
                obtainPoToken: () => new Promise((resolve, reject) => pending.push({ resolve, reject })),
            });
            assert.equal(runInContext(script, page), "started");
            runInContext(script, page);
            if (finishNewFirst) {
                pending[1].resolve([4, 5, 6]);
                await setImmediate();
            }
            if (outcome === "success") pending[0].resolve([1, 2, 3]);
            else pending[0].reject(new Error("cancelled request failed"));
            await setImmediate();
            assert.equal(page.result_.state, finishNewFirst ? "ready" : "running");

            pending[1].resolve([4, 5, 6]);
            await setImmediate();
            assert.equal(page.result_.state, "ready");
            assert.equal(page.result_.value, "4,5,6");
        });
    }
}

test("a synchronous throw is reported instead of timing out", () => {
    const page = createContext({ obtainPoToken: () => { throw new Error("no VM"); } });
    runInContext(script, page);
    assert.equal(page.result_.state, "error");
    assert.match(page.result_.value, /no VM/);
});

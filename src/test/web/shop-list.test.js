const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

test("shop sorting discards older requests and starts a new result list at page one", async () => {
    const html = fs.readFileSync(path.join(__dirname, "../../../web/shop-list.html"), "utf8");
    const script = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)].at(-1)[1];
    const requests = [];
    let app;
    const tick = () => new Promise(resolve => setImmediate(resolve));
    vm.runInNewContext(script, {
        Vue: function (options) { app = Object.assign(options.data, options.methods); },
        util: {},
        console,
        axios: {
            get(url, { params }) {
                return new Promise(resolve => requests.push({ params, resolve }));
            }
        }
    });

    app.queryShops();
    app.sortAndQuery("score");
    app.queryShops();
    assert.equal(requests.length, 2);
    assert.equal(requests[1].params.current, 1);
    requests[1].resolve({ data: [{ id: 9, images: "ranked" }] });
    await tick();
    requests[0].resolve({ data: [{ id: 2, images: "obsolete" }] });
    await tick();
    assert.deepEqual(Array.from(app.shops, shop => shop.id), [9]);
    app.queryShops();
    assert.equal(requests[2].params.current, 2);
    requests[2].resolve({ data: [] });
    await tick();
    app.queryShops();
    assert.equal(requests.length, 3);
});

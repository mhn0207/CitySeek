const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const html = fs.readFileSync(path.join(__dirname, "../../../web/shop-list.html"), "utf8");

function loadShopList() {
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
    return { app, requests, tick };
}

function shops(first, count) {
    return Array.from({ length: count }, (_, index) => ({ id: first + index, images: "shop" }));
}

test("shop sorting discards older requests and starts a new result list at page one", async () => {
    const { app, requests, tick } = loadShopList();
    app.queryShops();
    app.sortAndQuery("score");
    app.queryShops();
    assert.equal(requests.length, 2);
    assert.equal(requests[1].params.current, 1);
    requests[1].resolve({ data: shops(9, 5) });
    await tick();
    requests[0].resolve({ data: [{ id: 2, images: "obsolete" }] });
    await tick();
    assert.deepEqual(Array.from(app.shops, shop => shop.id), [9, 10, 11, 12, 13]);
    app.queryShops();
    assert.equal(requests[2].params.current, 2);
    requests[2].resolve({ data: [] });
    await tick();
    app.queryShops();
    assert.equal(requests.length, 3);
});

test("a short final page ends pagination without an extra request", async () => {
    const { app, requests, tick } = loadShopList();
    app.queryShops();
    requests[0].resolve({ data: shops(1, 5) });
    await tick();
    assert.equal(app.exhausted, false);

    const bottom = { target: { scrollTop: 600, offsetHeight: 400, scrollHeight: 1000 } };
    app.onScroll(bottom);
    app.queryShops();
    assert.equal(requests.length, 2);
    assert.equal(requests[1].params.current, 2);
    requests[1].resolve({ data: shops(6, 2) });
    await tick();

    assert.equal(app.shops.length, 7);
    assert.equal(app.exhausted, true);
    app.queryShops();
    app.onScroll(bottom);
    assert.equal(requests.length, 2);
});

function loadVue() {
    const source = fs.readFileSync(path.join(__dirname, "../../../web/js/vue.js"), "utf8");
    const sandbox = {
        document: {
            createElement() {
                return { set innerHTML(text) { this.textContent = text; } };
            }
        }
    };
    vm.runInNewContext(source, sandbox);
    return sandbox.Vue;
}

test("shop distance renders zero metres and hides missing distances", () => {
    const template = html.match(/<span\b[^>]*>[^\r\n]*s\.distance\.toFixed[^\r\n]*?<\/span>/)[0];
    const Vue = loadVue();
    const compiled = Vue.compile(template);
    const renderedDistance = shop => {
        const app = new Vue({ ...compiled, data: () => ({ s: shop }) });
        return app._render().children?.[0]?.text;
    };
    assert.equal(renderedDistance({ distance: 0 }), "0.0m");
    assert.equal(renderedDistance({ distance: null }), undefined);
    assert.equal(renderedDistance({}), undefined);
});

test("load more can request another page without a scroll event", () => {
    const button = html.match(/<button\b[^>]*\bshop-load-more\b[^>]*>[\s\S]*?<\/button>/)[0];
    const Vue = loadVue();
    let requests = 0;
    const app = new Vue({
        ...Vue.compile(button),
        data: () => ({ shops: [], loading: false, exhausted: false }),
        methods: { queryShops() { requests++; } }
    });

    assert.equal(app._render().isComment, true);
    app.shops = [{ id: 1 }];
    const rendered = app._render();
    assert.equal(rendered.tag, "button");
    assert.equal(rendered.data.attrs.disabled, false);
    rendered.data.on.click();
    assert.equal(requests, 1);

    app.loading = true;
    assert.equal(app._render().data.attrs.disabled, true);
    app.loading = false;
    app.exhausted = true;
    assert.equal(app._render().isComment, true);
});

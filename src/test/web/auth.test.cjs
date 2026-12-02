const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const webDir = path.resolve(__dirname, "../../../web");
function blogPage(token) {
  const requests = [];
  let rejectResponse;
  let methods;
  const context = vm.createContext({
    axios: {
      defaults: {},
      interceptors: {
        request: {use() {}},
        response: {use(success, failure) { rejectResponse = failure; }},
      },
      get(url, config) {
        requests.push({url, config});
        return Promise.resolve({data: {id: 1}});
      },
    },
    Vue: function(options) { methods = options.methods; },
    location: {href: "/blog-detail.html?id=1"},
    sessionStorage: {
      getItem() { return token; },
      removeItem() { token = null; },
    },
    console: {log() {}},
    setTimeout(fn) { fn(); },
  });
  vm.runInContext(fs.readFileSync(path.join(webDir, "js/common.js"), "utf8"), context);
  const html = fs.readFileSync(path.join(webDir, "blog-detail.html"), "utf8");
  vm.runInContext(html.match(/<script>([\s\S]*?)<\/script>/)[1], context);
  return {context, requests, rejectResponse, methods};
}

test("a guest can read a public blog without loading private session data", () => {
  const page = blogPage(null);
  page.methods.queryLoginUser();
  assert.equal(page.requests.length, 0);
});

test("login offers the supported code flow and legacy password bookmarks reach it", () => {
  const login = fs.readFileSync(path.join(webDir, "login.html"), "utf8");
  const legacy = fs.readFileSync(path.join(webDir, "login2.html"), "utf8");
  assert.match(login, /v-model="form\.code"/);
  assert.doesNotMatch(login, /href="\/login2\.html"/);
  assert.match(legacy, /http-equiv="refresh" content="0;url=\/login\.html"/);
  assert.doesNotMatch(legacy, /form\.password/);
});

test("an expired optional session keeps the public page while protected actions still open login", async () => {
  const page = blogPage("expired-token");
  page.methods.queryLoginUser.call({blog: {userId: 1}});
  const [{url, config}] = page.requests;
  assert.equal(url, "/user/me");
  assert.equal(config.optionalAuth, true);
  config.headers = {authorization: "expired-token"};
  await assert.rejects(page.rejectResponse({config, response: {status: 401}}));
  assert.equal(page.context.sessionStorage.getItem("token"), null);
  assert.equal(page.context.location.href, "/blog-detail.html?id=1");
  await assert.rejects(page.rejectResponse({config: {}, response: {status: 401}}));
  assert.equal(page.context.location.href, "/login.html");
});

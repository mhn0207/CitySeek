const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const test = require("node:test");
const vm = require("node:vm");

const web = path.join(__dirname, "../../../web");
const blogHtml = fs.readFileSync(path.join(web, "blog-detail.html"), "utf8");

function openBlog(get) {
    let page;
    vm.runInNewContext(blogHtml.match(/<script>\s*([\s\S]*?)<\/script>/)[1], {
        axios: {get},
        util: {},
        Vue: function (options) {
            page = Object.assign(options.data, options.methods, {blog: {id: 9}});
        }
    });
    return page;
}

test("the detail page renders real comments and loads only remaining pages", async () => {
    const calls = [];
    const page = openBlog(async (url, {params}) => {
        assert.equal(url, "/blog-comments/of/blog/scroll");
        assert.equal(params.blogId, 9);
        calls.push(params.beforeId);
        if (params.beforeId) {
            assert.equal(params.beforeTime, "2026-12-01T10:00:00");
            return {data: {list: [{id: 1, content: "older comment"}]}};
        }
        return {data: {list: [{id: 2, content: "newer comment"}], total: 2,
            next: {beforeId: "2", beforeTime: "2026-12-01T10:00:00"}}};
    });
    await Promise.all([page.loadComments(), page.loadComments()]);
    await page.loadComments();
    await page.loadComments();

    assert.deepEqual(calls, [undefined, "2"]);
    assert.deepEqual(Array.from(page.comments, comment => comment.content), ["newer comment", "older comment"]);
    assert.equal(page.commentTotal, 2);
    assert.match(blogHtml, /this\.queryLikeList\(id\);\s*this\.loadComments\(\);/);
    assert.match(blogHtml, /v-for="comment in comments"/);
    assert.match(blogHtml, /{{comment\.content}}/);
});

test("a failed comments request retries the first page and displays the empty state", async () => {
    let requests = 0;
    const page = openBlog(async (url, {params}) => {
        assert.equal(params.beforeId, undefined);
        if (++requests === 1) throw new Error("offline");
        return {data: {list: [], total: 0}};
    });
    await page.loadComments();
    assert.equal(page.commentsFailed, true);
    assert.equal(page.commentTotal, null);
    await page.loadComments();
    await page.loadComments();

    assert.equal(requests, 2);
    assert.equal(page.commentsFailed, false);
    assert.equal(page.commentTotal, 0);
    assert.match(blogHtml, /v-else-if="commentTotal === 0">暂无评论/);
});

test("an inserted comment does not repeat a row when the next request is retried", async () => {
    const ids = [6, 5, 4, 3, 2, 1];
    const beforeTime = "2026-12-01T10:00:00";
    let requests = 0;
    const page = openBlog(async (url, {params}) => {
        if (++requests === 1) return {data: {
            list: ids.slice(0, 5).map(id => ({id})), total: ids.length, next: {beforeTime, beforeId: "2"}
        }};
        assert.equal(params.beforeId, "2");
        assert.equal(params.beforeTime, beforeTime);
        if (requests === 2) throw new Error("network interrupted");
        return {data: {list: ids.filter(id => id < Number(params.beforeId)).map(id => ({id}))}};
    });

    await page.loadComments();
    ids.unshift(7);
    await page.loadComments();
    assert.equal(page.commentsFailed, true);
    await page.loadComments();
    await page.loadComments();
    assert.equal(requests, 3);
    assert.deepEqual(Array.from(page.comments, comment => comment.id), [6, 5, 4, 3, 2, 1]);
    assert.equal(page.commentTotal, 6);
});

test("shop and blog detail pages show no fixed sample reviews", () => {
    const shopHtml = fs.readFileSync(path.join(web, "shop-detail.html"), "utf8");
    for (const html of [shopHtml, blogHtml]) {
        assert.doesNotMatch(html, /v-for="i in 3"|查看全部119条评价|叶小乙/);
    }
});

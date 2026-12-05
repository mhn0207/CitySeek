package com.cityseek.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class BlogCommentsIntegrationTest extends ContainerIntegrationTest {
    private static final String SCROLL = "/blog-comments/of/blog/scroll";
    private static final String CREATED_AT = "2026-12-01 10:00:00";

    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void newerCommentsInsertedBetweenRequestsDoNotShiftTheNextPage() throws Exception {
        for (int id = 1; id <= 6; id++) insert(id, 4, 0, CREATED_AT);
        insert(9, 4, 0, "2026-12-01 09:00:00");
        insert(11, 4, 1, CREATED_AT);
        insert(12, 5, 0, CREATED_AT);

        var response = mvc.perform(get(SCROLL).param("blogId", "4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(7))
                .andExpect(jsonPath("$.data.list[*].id", contains(6, 5, 4, 3, 2)))
                .andReturn().getResponse();
        JsonNode cursor = json.readTree(response.getContentAsByteArray()).path("data").path("next");
        insert(7, 4, 0, CREATED_AT);
        insert(8, 4, 0, "2026-12-01 11:00:00");

        mvc.perform(get(SCROLL).param("blogId", "4")
                        .param("beforeTime", cursor.path("beforeTime").asText())
                        .param("beforeId", cursor.path("beforeId").asText()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.list[*].id", contains(1, 9)))
                .andExpect(jsonPath("$.data.next").doesNotExist());

        mvc.perform(get("/blog-comments/of/blog").param("blogId", "4").param("current", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(9))
                .andExpect(jsonPath("$.data[*].id", contains(3, 2, 1, 9)));

        mvc.perform(get(SCROLL).param("blogId", "4").param("beforeId", "2"))
                .andExpect(jsonPath("$.success").value(false));
    }

    private void insert(long id, long blogId, int state, String createdAt) {
        jdbc.update("""
                INSERT INTO tb_blog_comments (id, user_id, blog_id, content, status, create_time)
                VALUES (?, 2, ?, 'CitySeek cursor test', ?, ?)
                """, id, blogId, state, createdAt);
    }
}

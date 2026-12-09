package team.acg.access.assets.store;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:store-test;MODE=MySQL;DB_CLOSE_DELAY=-1")
class StoreControllerTest {
    @Autowired MockMvc mvc;

    @Test
    void persistsDeclaredPortalDocuments() throws Exception {
        mvc.perform(post("/api/store").contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"operation":"create","key":"assetLabelCustomTemplatesV1","value":[
                      {"key":"custom_test","name":"测试模板","settings":{}}
                    ]}
                    """))
            .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true));

        mvc.perform(get("/api/store/item").param("key", "assetLabelCustomTemplatesV1"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.found").value(true))
            .andExpect(jsonPath("$.value").isArray());
    }

    @Test
    void rejectsTheAssetKeyThatMigratedToTheDomainApi() throws Exception {
        mvc.perform(post("/api/store").contentType(MediaType.APPLICATION_JSON)
                .content("{\"operation\":\"create\",\"key\":\"assetPortalAssets\",\"value\":[]}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsUnsafeKeys() throws Exception {
        mvc.perform(post("/api/store").contentType(MediaType.APPLICATION_JSON)
                .content("{\"operation\":\"save\",\"key\":\"../unsafe\",\"value\":true}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsUnknownOrMalformedPortalDocuments() throws Exception {
        mvc.perform(post("/api/store").contentType(MediaType.APPLICATION_JSON)
                .content("{\"operation\":\"save\",\"key\":\"arbitraryFeatureFlag\",\"value\":true}"))
            .andExpect(status().isBadRequest());

        mvc.perform(post("/api/store").contentType(MediaType.APPLICATION_JSON)
                .content("{\"operation\":\"save\",\"key\":\"assetLocationTree\",\"value\":{}}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsPrivilegeEscalationAndDuplicateTreeNodes() throws Exception {
        mvc.perform(post("/api/store").contentType(MediaType.APPLICATION_JSON)
                .content("{\"operation\":\"create\",\"key\":\"assetPortalRegisteredUsers\",\"value\":[{\"account\":\"user\",\"name\":\"用户\",\"roleCode\":\"super_admin\"}]}"))
            .andExpect(status().isBadRequest());

        mvc.perform(put("/api/config/catalog/locations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"value\":[{\"id\":\"same\",\"name\":\"A\"},{\"id\":\"same\",\"name\":\"B\"}]}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void writesCatalogThroughDedicatedEndpointButRejectsLocalIdentityWrites() throws Exception {
        mvc.perform(post("/api/store").contentType(MediaType.APPLICATION_JSON)
                .content("{\"operation\":\"save\",\"key\":\"assetCategoryTree\",\"value\":[{\"id\":\"cat-1\",\"name\":\"电脑\",\"children\":[]}]}"))
            .andExpect(status().isBadRequest());

        mvc.perform(put("/api/config/catalog/categories").contentType(MediaType.APPLICATION_JSON)
                .content("{\"value\":[{\"id\":\"cat-1\",\"name\":\"电脑\",\"children\":[]}]}"))
            .andExpect(status().isOk());
        mvc.perform(get("/api/store"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.values.assetCategoryTree[0].id").value("cat-1"));
        mvc.perform(put("/api/config/security/users").contentType(MediaType.APPLICATION_JSON)
            .content("{\"value\":[{\"account\":\"user\",\"name\":\"用户\",\"roleCode\":\"employee\"}]}"))
            .andExpect(status().isNotFound());
    }

    @Test
    void persistsCategoryNotificationRulesAndRejectsUnknownTypes() throws Exception {
        mvc.perform(put("/api/config/settings/category-notify").contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"value":{"version":1,"rules":[{
                      "categoryIds":["cat-it","cat-admin"],"categoryNames":["IT设备","行政资产"],"inheritChildren":true,
                      "notifyTypes":["request-borrow","handover-complete"],
                      "recipients":[{"subject":"it-admin","name":"IT管理员","email":"it@example.com"}]
                    }]}}
                    """))
            .andExpect(status().isOk());

        mvc.perform(get("/api/store"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.values.assetCategoryNotifyConfigV1.rules[0].categoryIds[0]").value("cat-it"))
            .andExpect(jsonPath("$.values.assetCategoryNotifyConfigV1.rules[0].categoryIds[1]").value("cat-admin"))
            .andExpect(jsonPath("$.values.assetCategoryNotifyConfigV1.rules[0].recipients[0].email")
                .value("it@example.com"));

        mvc.perform(put("/api/config/settings/category-notify").contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"value":{"version":1,"rules":[{
                      "categoryIds":["cat-it"],"categoryNames":["IT设备"],"notifyTypes":["unknown-event"],
                      "recipients":[{"subject":"it-admin","name":"IT管理员","email":"it@example.com"}]
                    }]}}
                    """))
            .andExpect(status().isBadRequest());
    }
}

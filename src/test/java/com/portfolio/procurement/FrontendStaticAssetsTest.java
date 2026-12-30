package com.portfolio.procurement;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.portfolio.procurement.integration.AbstractPostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class FrontendStaticAssetsTest extends AbstractPostgresIntegrationTest {

    @Autowired private MockMvc mockMvc;

    @Test
    void indexHtmlAndStaticAssetsArePubliclyServed() throws Exception {
        mockMvc.perform(get("/")).andExpect(status().isOk()).andExpect(forwardedUrl("index.html"));

        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Procurement Agent")));

        for (String asset :
                new String[] {
                    "/styles/tokens.css",
                    "/styles/layout.css",
                    "/styles/components.css",
                    "/styles/views.css",
                    "/styles/public.css",
                    "/js/api.js",
                    "/js/domain.js",
                    "/js/app.js",
                    "/js/ui/dom.js",
                    "/js/ui/feedback.js",
                    "/js/ui/manual-order-modal.js",
                    "/js/views/home.js",
                    "/js/views/login.js",
                    "/js/views/assistant.js",
                    "/js/views/orders.js",
                    "/js/views/approvals.js",
                    "/js/views/resources.js",
                    "/js/views/suppliers.js",
                    "/js/views/audit.js"
                }) {
            mockMvc.perform(get(asset)).andExpect(status().isOk());
        }

        mockMvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
    }
}

package com.kartik.ordertracking.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:parcel;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop", "app.database-only=true",
        "spring.kafka.listener.auto-startup=false", "CACHE_ENABLED=false",
        "ADMIN_PASSWORD=integration-test-only"})
@AutoConfigureMockMvc
class AccessTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    final String root = "/api/orders";
    String credentials(String user) {
        return "{\"username\":\""+user+"\",\"password\":\"integration-test-only\"}";
    }
    String session(String path, String user) throws Exception {
        var r = mvc.perform(post("/api/auth/"+path).contentType("application/json").content(credentials(user)))
                .andExpect(status().isOk()).andReturn();
        return "Bearer "+json.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }
    @Test void guestsAndInvalidTokensCannotRead() throws Exception {
        mvc.perform(get(root)).andExpect(status().isUnauthorized());
        mvc.perform(get(root).header("Authorization","Bearer invalid")).andExpect(status().isUnauthorized());
    }
    @Test void reservedNameAndBadLogin() throws Exception {
        mvc.perform(post("/api/auth/signup").contentType("application/json").content(credentials("ADMIN")))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/auth/login").contentType("application/json").content(credentials("missing")))
                .andExpect(status().isUnauthorized());
    }
    @Test void privateOrdersAndAdminWorkflow() throws Exception {
        session("signup","first.user");
        String one=session("login","first.user"), two=session("signup","second.user"), admin=session("login","admin");
        var r = mvc.perform(post(root).header("Authorization",one).contentType("application/json")
                .content("{\"customerName\":\"Demo\",\"productName\":\"Book\",\"quantity\":1,\"totalAmount\":500}"))
                .andExpect(status().isCreated()).andReturn();
        String item=root+"/"+json.readTree(r.getResponse().getContentAsString()).get("id").asLong();
        mvc.perform(get(root).header("Authorization",two)).andExpect(content().json("[]"));
        mvc.perform(get(item).header("Authorization",two)).andExpect(status().isNotFound());
        mvc.perform(patch(item+"/status").header("Authorization",two).contentType("application/json")
                .content("{\"status\":\"CANCELLED\"}")).andExpect(status().isNotFound());
        mvc.perform(patch(item+"/status").header("Authorization",one).contentType("application/json")
                .content("{\"status\":\"CONFIRMED\"}")).andExpect(status().isForbidden());
        mvc.perform(patch(item+"/status").header("Authorization",admin).contentType("application/json")
                .content("{\"status\":\"DELIVERED\"}")).andExpect(status().isConflict());
        mvc.perform(patch(item+"/status").header("Authorization",admin).contentType("application/json")
                .content("{\"status\":\"CONFIRMED\"}")).andExpect(status().isOk());
        mvc.perform(get(root+"?status=CONFIRMED").header("Authorization",one))
                .andExpect(jsonPath("$[0].status").value("CONFIRMED"));
    }
}

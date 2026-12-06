package org.marinelens;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;

class AuthTest {
  @AdminOnly
  @RestController
  @RequestMapping("/api/admin/models")
  static class ProtectedEndpoints {
    @GetMapping("/readiness")
    public String readiness() {
      return "protected";
    }

    @PostMapping
    public String write() {
      return "protected";
    }
  }

  @RestController
  static class OtherEndpoints {
    @GetMapping("/api/ordinary")
    public String ordinary() {
      return "ordinary";
    }

    @AdminOnly
    @GetMapping("/api/protected-method")
    public String marked() {
      return "protected";
    }
  }

  static class AccountDb extends JdbcTemplate {
    String role;

    AccountDb(String role) {
      this.role = role;
    }

    @Override
    public List<Map<String, Object>> queryForList(String sql, Object... args) {
      return List.of(Map.of("id", "test-user", "username", "test-user", "account_role", role));
    }
  }

  MockMvc mvc(String role) {
    return MockMvcBuilders.standaloneSetup(new ProtectedEndpoints(), new OtherEndpoints())
        .addInterceptors(new Auth(new AccountDb(role)))
        .setControllerAdvice(new ApiErrors())
        .build();
  }

  @Test
  void ordinaryUserCannotReadOrWriteViaMatrixParameters() throws Exception {
    var mvc = mvc("USER");
    for (String prefix : List.of("/api/admin", "/api/admin;v=1")) {
      mvc.perform(
              get(prefix + "/models/readiness").header("Authorization", "Bearer test-memory-only"))
          .andExpect(status().isForbidden());
      mvc.perform(post(prefix + "/models").header("Authorization", "Bearer test-memory-only"))
          .andExpect(status().isForbidden());
    }
    mvc.perform(
            get("/marine/api/admin;v=1/models/readiness")
                .contextPath("/marine")
                .header("Authorization", "Bearer test-memory-only"))
        .andExpect(status().isForbidden());
  }

  @Test
  void adminCanUseResolvedHandlerRegardlessOfRawPrefix() throws Exception {
    var mvc = mvc("ADMIN");
    for (String prefix : List.of("/api/admin", "/api/admin;v=1")) {
      mvc.perform(
              get(prefix + "/models/readiness").header("Authorization", "Bearer test-memory-only"))
          .andExpect(status().isOk());
      mvc.perform(post(prefix + "/models").header("Authorization", "Bearer test-memory-only"))
          .andExpect(status().isOk());
    }
  }

  @Test
  void methodMarkerAndOrdinaryEndpointsRemainDistinct() throws Exception {
    var mvc = mvc("USER");
    mvc.perform(get("/api/protected-method").header("Authorization", "Bearer test-memory-only"))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/ordinary").header("Authorization", "Bearer test-memory-only"))
        .andExpect(status().isOk());
    mvc.perform(get("/api/admin/models/readiness")).andExpect(status().isUnauthorized());
  }

  @Test
  void bothRealAdministratorControllersCarryTheMarker() {
    assertTrue(AdminApi.class.isAnnotationPresent(AdminOnly.class));
    assertTrue(ModelManagementApi.class.isAnnotationPresent(AdminOnly.class));
  }
}

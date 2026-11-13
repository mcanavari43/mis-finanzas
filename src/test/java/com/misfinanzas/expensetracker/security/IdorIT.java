package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.CategoryBudget;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.support.TestUsers;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Two-user proof of tenant isolation (spec R5.1, R5.2). User B owns a full
 * data set; user A (the intruder) addresses it by id on every route that
 * takes one, and through category references in forms. Every attempt must be
 * a 404 (or, for a form that only names a category, must stay inside A's own
 * data) and no table row may change. A guard test enumerates the controller's
 * {@code {id}} routes and fails when one is missing from {@link #PROBES}.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:IdorIT;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@Transactional
class IdorIT {

    /** B's distinctive values: they must never show up in A's responses. */
    private static final String B_CONCEPT = "B-secret-concept";
    private static final String B_CATEGORY = "B-secret-category";
    private static final String B_AMOUNT = "987654.32";
    private static final LocalDate DATE = LocalDate.of(2026, 6, 10);

    /**
     * One attempt by A against one of B's resources. {@code path} and params (names and values) may use {@code {tx}}, {@code {budget}},
     * {@code {cat}}, {@code {cat2}} (B's second category), {@code {token}} (B's ingest token) and {@code {own}} (A's own category).
     */
    record Probe(String name, HttpMethod method, String routePattern, String path, Map<String, String> params) {

        @Override
        public String toString() {
            return name;
        }

        String routeKey() {
            return method + " " + routePattern;
        }
    }

    private static Probe probe(String name, HttpMethod method, String routePattern, String path,
                               String... keyValues) {
        java.util.LinkedHashMap<String, String> params = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            params.put(keyValues[i], keyValues[i + 1]);
        }
        return new Probe(name, method, routePattern, path, params);
    }

    private static final String[] TX_FORM = {"type", "EXPENSE", "amount", "1.00", "currency", "EUR",
            "date", "2026-06-10", "concept", "hijacked", "newCategory", "Hijack"};

    /** Every {id} route, attacked by id. The guard test keeps this table complete. */
    static final List<Probe> PROBES = List.of(
            probe("view the edit form of B's transaction", HttpMethod.GET,
                    "/transactions/{id}/edit", "/transactions/{tx}/edit"),
            probe("update B's transaction", HttpMethod.POST,
                    "/transactions/{id}", "/transactions/{tx}", TX_FORM),
            probe("delete B's transaction", HttpMethod.POST,
                    "/transactions/{id}/delete", "/transactions/{tx}/delete"),
            probe("mark B's transaction as reviewed", HttpMethod.POST,
                    "/transactions/{id}/reviewed", "/transactions/{tx}/reviewed"),
            probe("rename B's category", HttpMethod.POST,
                    "/categories/{id}/rename", "/categories/{cat}/rename", "name", "Renamed by A"),
            probe("merge B's category into another of B's", HttpMethod.POST,
                    "/categories/{id}/merge", "/categories/{cat}/merge", "targetId", "{cat2}"),
            probe("delete B's category", HttpMethod.POST,
                    "/categories/{id}/delete", "/categories/{cat}/delete"),
            probe("recolour B's category", HttpMethod.POST,
                    "/categories/{id}/color", "/categories/{cat}/color", "slot", "7"),
            probe("mark B's category as fixed", HttpMethod.POST,
                    "/categories/{id}/kind", "/categories/{cat}/kind", "kind", "FIXED"),
            probe("revoke B's ingest token", HttpMethod.POST,
                    "/settings/ingest-tokens/{id}/revoke", "/settings/ingest-tokens/{token}/revoke"));

    /** Attacks that reference B's resources through a form body instead of the path. */
    static final List<Probe> FORM_PROBES = List.of(
            probe("file a new expense under B's category by id", HttpMethod.POST,
                    "/transactions", "/transactions", "type", "EXPENSE", "amount", "1.00", "currency", "EUR",
                    "date", "2026-06-10", "concept", "hijacked", "categoryId", "{cat}"),
            probe("confirm a receipt under B's category by id", HttpMethod.POST,
                    "/confirm", "/confirm", "amount", "1.00", "currency", "EUR",
                    "date", "2026-06-10", "concept", "hijacked", "categoryId", "{cat}"),
            probe("merge A's own category into B's category", HttpMethod.POST,
                    "/categories/{own}/merge", "/categories/{own}/merge", "targetId", "{cat}"),
            probe("set a budget on B's category from the Customize form", HttpMethod.POST,
                    "/customize/budgets", "/customize/budgets", "currency", "EUR", "limits[{own}]", "5.00",
                    "limits[{cat}]", "5.00"));

    /**
     * Routes with a path variable that is not a tenant resource id, so nothing to attack by id: a language code,
     * and an invitation id on two admin-only routes (invitations belong to no user; {@code AdminControllerIT} and
     * {@code AdminInvitationEmailIntegrationTest} prove that everyone but an admin gets 404 there).
     */
    static final Set<String> NON_RESOURCE_ROUTES = Set.of("/locale/{lang}", "/admin/invitations/{id}/shared",
            "/admin/invitations/{id}/email");

    static Stream<Probe> idRouteProbes() {
        return PROBES.stream();
    }

    static Stream<Probe> formProbes() {
        return FORM_PROBES.stream();
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CategoryBudgetRepository budgetRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    private long userA;
    private long userB;
    private long bTransaction;
    private long bBudget;
    private long bCategory;
    private long bSecondCategory;
    private long aCategoryId;
    private long bIngestToken;

    @BeforeEach
    void createTwoUsersWithData() {
        userA = Owners.create(userRepository, "intruder-a@example.com");
        userB = Owners.create(userRepository, "victim-b@example.com");

        Category aCategory = categoryRepository.save(new Category(userA, "Transporte", "transporte"));
        aCategoryId = aCategory.getId();
        transactionRepository.save(new Transaction(userA, TransactionType.EXPENSE, new BigDecimal("12.00"), "EUR",
                DATE, "A-own-concept", aCategory));

        Category category = categoryRepository.save(new Category(userB, B_CATEGORY, "b-secret-category"));
        Transaction transaction = transactionRepository.save(new Transaction(userB, TransactionType.EXPENSE,
                new BigDecimal(B_AMOUNT), "EUR", DATE, B_CONCEPT, category));
        CategoryBudget budget = budgetRepository.save(new CategoryBudget(userB, category, "EUR",
                CategoryBudget.FROM_THE_BEGINNING, new BigDecimal("500.00")));
        Category second = categoryRepository.save(new Category(userB, "B-second-category", "b-second-category"));
        entityManager.flush();
        bSecondCategory = second.getId();
        bCategory = category.getId();
        bTransaction = transaction.getId();
        bBudget = budget.getId();
        jdbc.update("""
                INSERT INTO ingest_token (user_id, token_hash, label, lang, zone_id, created_at)
                VALUES (?, ?, 'B phone', 'es', 'Europe/Rome', CURRENT_TIMESTAMP)""", userB, "b".repeat(64));
        bIngestToken = jdbc.queryForObject("SELECT id FROM ingest_token WHERE user_id = ?", Long.class, userB);
    }

    // ---- by id on every route -------------------------------------------------------------

    @ParameterizedTest(name = "A tries to {0}")
    @MethodSource("idRouteProbes")
    void aForeignIdIsA404_andNothingChanges(Probe probe) throws Exception {
        List<Map<String, Object>> before = snapshot();

        mockMvc.perform(request(probe).with(csrf()).with(user(TestUsers.principal(userA))))
                .andExpect(status().isNotFound());

        assertThat(snapshot()).as("no row may change").isEqualTo(before);
    }

    @ParameterizedTest(name = "A tries to {0}")
    @MethodSource("idRouteProbes")
    void aForeignIdLooksLikeAnIdThatDoesNotExist(Probe probe) throws Exception {
        String foreign = mockMvc.perform(request(probe).with(csrf()).with(user(TestUsers.principal(userA))))
                .andReturn().getResponse().getContentAsString();
        String missing = mockMvc.perform(request(probe, 999_999L, 999_999L, 999_999L, 999_999L, 999_999L).with(csrf())
                        .with(user(TestUsers.principal(userA))))
                .andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();

        assertThat(withoutCsrfTokens(foreign)).as("the 404 must not tell a foreign id from a missing one")
                .isEqualTo(withoutCsrfTokens(missing));
    }

    @ParameterizedTest(name = "the owner can still {0}")
    @MethodSource("idRouteProbes")
    void theSameRequestIsNotA404ForTheOwner(Probe probe) throws Exception {
        // Guards against a vacuous suite: the 404 above must come from ownership, not from a bad URL or form.
        mockMvc.perform(request(probe).with(csrf()).with(user(TestUsers.principal(userB))))
                .andExpect(result -> assertThat(result.getResponse().getStatus()).isIn(200, 302, 303));
    }

    // ---- cross-tenant category references through forms -----------------------------------

    @ParameterizedTest(name = "A tries to {0}")
    @MethodSource("formProbes")
    void aForeignCategoryIdInAFormIsA404_andNothingChanges(Probe probe) throws Exception {
        List<Map<String, Object>> before = snapshot();

        mockMvc.perform(request(probe).with(csrf()).with(user(TestUsers.principal(userA))))
                .andExpect(status().isNotFound());

        assertThat(snapshot()).as("no row may change").isEqualTo(before);
    }

    @Test
    void aCategoryNameThatBAlsoUsesCreatesAnOwnCategoryForA_andLeavesBsUntouched() throws Exception {
        List<Map<String, Object>> bBefore = rowsOf(userB);

        mockMvc.perform(post("/transactions").with(csrf()).with(user(TestUsers.principal(userA)))
                        .param("type", "EXPENSE").param("amount", "3.00").param("currency", "EUR")
                        .param("date", "2026-06-11").param("concept", "A-purchase").param("newCategory", B_CATEGORY))
                .andExpect(status().is3xxRedirection());

        assertThat(rowsOf(userB)).as("B's rows").isEqualTo(bBefore);
        Long usedCategoryOwner = jdbc.queryForObject("""
                SELECT c.user_id FROM transactions t JOIN categories c ON c.id = t.category_id
                WHERE t.concept = 'A-purchase'""", Long.class);
        Long usedCategoryId = jdbc.queryForObject("SELECT category_id FROM transactions WHERE concept = 'A-purchase'",
                Long.class);
        assertThat(usedCategoryOwner).isEqualTo(userA);
        assertThat(usedCategoryId).isNotEqualTo(bCategory);
    }

    @Test
    void confirmingAReceiptWithBsCategoryNameStaysInAsData() throws Exception {
        List<Map<String, Object>> bBefore = rowsOf(userB);

        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(userA)))
                        .param("type", "EXPENSE").param("amount", "4.00").param("currency", "EUR")
                        .param("date", "2026-06-12").param("concept", "A-receipt").param("newCategory", B_CATEGORY))
                .andExpect(status().is3xxRedirection());

        assertThat(rowsOf(userB)).as("B's rows").isEqualTo(bBefore);
        assertThat(jdbc.queryForObject("""
                SELECT c.user_id FROM transactions t JOIN categories c ON c.id = t.category_id
                WHERE t.concept = 'A-receipt'""", Long.class)).isEqualTo(userA);
    }

    // ---- reads ----------------------------------------------------------------------------

    @ParameterizedTest(name = "A''s {0} shows nothing of B")
    @MethodSource("readPages")
    void readsAreEmptyForAUserWithoutData(String path) throws Exception {
        long newcomer = Owners.create(userRepository, "newcomer@example.com");

        String body = mockMvc.perform(get(path).param("period", "2026-06").with(user(TestUsers.principal(newcomer))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(B_CONCEPT, B_CATEGORY, "987654", "A-own-concept");
    }

    static Stream<String> readPages() {
        return Stream.of("/transactions", "/dashboard", "/insights", "/customize", "/transactions/new");
    }

    @Test
    void aSeesOnlyOwnRowsInTheLedgerAndNotBs() throws Exception {
        String body = mockMvc.perform(get("/transactions").param("period", "2026-06")
                        .with(user(TestUsers.principal(userA))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).contains("A-own-concept").doesNotContain(B_CONCEPT, "987654");
    }

    // ---- guard ----------------------------------------------------------------------------

    @Test
    void everyControllerRouteWithAnIdPathVariableIsAttackedByThisSuite() {
        Set<String> routes = new TreeSet<>();
        Set<String> allowListed = new TreeSet<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : handlerMapping.getHandlerMethods().entrySet()) {
            if (!entry.getValue().getBeanType().getPackageName().startsWith("com.misfinanzas")) {
                continue;
            }
            Set<String> patterns = entry.getKey().getPathPatternsCondition().getPatternValues();
            Set<org.springframework.web.bind.annotation.RequestMethod> methods = entry.getKey()
                    .getMethodsCondition().getMethods();
            for (String pattern : patterns) {
                if (NON_RESOURCE_ROUTES.contains(pattern)) {
                    allowListed.add(pattern);
                } else if (hasPathVariable(pattern)) {
                    assertThat(methods).as("route %s must declare its HTTP method", pattern).isNotEmpty();
                    methods.forEach(method -> routes.add(method + " " + pattern));
                }
            }
        }
        Set<String> covered = new TreeSet<>();
        PROBES.forEach(probe -> covered.add(probe.routeKey()));

        assertThat(routes).as("routes with a path variable, found through RequestMappingHandlerMapping").isNotEmpty();
        assertThat(allowListed).as("the allow-list must not name routes that are gone")
                .isEqualTo(new TreeSet<>(NON_RESOURCE_ROUTES));
        assertThat(covered)
                .as("every route with a path variable must be in IdorIT.PROBES (or NON_RESOURCE_ROUTES), and PROBES must not name routes that are gone")
                .isEqualTo(routes);
    }

    @Test
    void theGuardRecognisesAnyPathVariable() {
        assertThat(hasPathVariable("/transactions/{id}/edit")).isTrue();
        assertThat(hasPathVariable("/things/{thingId}")).isTrue();
        assertThat(hasPathVariable("/x/{uuid}")).isTrue();
        assertThat(hasPathVariable("/x/{ref:[a-z]+}")).isTrue();
        assertThat(hasPathVariable("/transactions/new")).isFalse();
    }

    private static boolean hasPathVariable(String pattern) {
        return pattern.contains("{");
    }

    // ---- helpers --------------------------------------------------------------------------

    /** The layout embeds a per-request CSRF token; it is the only legitimate difference between two responses. */
    private static String withoutCsrfTokens(String html) {
        return html.replaceAll("(name=\"_csrf\" value=\")[^\"]*", "$1");
    }

    private MockHttpServletRequestBuilder request(Probe probe) {
        return request(probe, bTransaction, bBudget, bCategory, bSecondCategory, bIngestToken);
    }

    private MockHttpServletRequestBuilder request(Probe probe, long tx, long budget, long cat, long cat2,
                                                 long token) {
        String path = fill(probe.path(), tx, budget, cat, cat2, token);
        MockHttpServletRequestBuilder builder = probe.method() == HttpMethod.GET ? get(path) : post(path);
        probe.params().forEach((key, value) -> builder.param(fill(key, tx, budget, cat, cat2, token),
                fill(value, tx, budget, cat, cat2, token)));
        return builder;
    }

    /** {@code {own}} is always A's own category: only B's side is replaced by a missing id. */
    private String fill(String template, long tx, long budget, long cat, long cat2, long token) {
        return template.replace("{tx}", String.valueOf(tx)).replace("{budget}", String.valueOf(budget))
                .replace("{cat2}", String.valueOf(cat2)).replace("{cat}", String.valueOf(cat))
                .replace("{token}", String.valueOf(token)).replace("{own}", String.valueOf(aCategoryId));
    }

    /** All rows of the financial and ingest-token tables, whoever owns them. */
    private List<Map<String, Object>> snapshot() {
        entityManager.flush();
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        rows.addAll(jdbc.queryForList("SELECT * FROM categories ORDER BY id"));
        rows.addAll(jdbc.queryForList("SELECT * FROM transactions ORDER BY id"));
        rows.addAll(jdbc.queryForList("SELECT * FROM category_budgets ORDER BY id"));
        rows.addAll(jdbc.queryForList("SELECT * FROM ingest_token ORDER BY id"));
        return rows;
    }

    /** Only the rows owned by one user. */
    private List<Map<String, Object>> rowsOf(long userId) {
        entityManager.flush();
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        rows.addAll(jdbc.queryForList("SELECT * FROM categories WHERE user_id = ? ORDER BY id", userId));
        rows.addAll(jdbc.queryForList("SELECT * FROM transactions WHERE user_id = ? ORDER BY id", userId));
        rows.addAll(jdbc.queryForList("SELECT * FROM category_budgets WHERE user_id = ? ORDER BY id", userId));
        rows.addAll(jdbc.queryForList("SELECT * FROM ingest_token WHERE user_id = ? ORDER BY id", userId));
        return rows;
    }
}

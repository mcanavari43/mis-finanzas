package com.misfinanzas.expensetracker.admin;

import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import static org.assertj.core.api.Assertions.assertThat;

class AdminParamsTest {

    @Test
    void onlyAPositiveNumberIsASelection() {
        assertThat(AdminParams.parseId(" 12 ")).isEqualTo(12L);
        for (String bad : new String[] {null, "", "abc", "0", "-4", "1e3", "99999999999999999999"}) {
            assertThat(AdminParams.parseId(bad)).as(bad).isNull();
        }
    }

    @Test
    void onlyAllInAnyCaseIsTheAllOption() {
        assertThat(AdminParams.isAll(" ALL ")).isTrue();
        for (String other : new String[] {null, "", "open", "//evil.example", "alll"}) {
            assertThat(AdminParams.isAll(other)).as(other).isFalse();
        }
    }

    @Test
    void theSearchIsTrimmedAndCut() {
        assertThat(AdminParams.normalizeQuery("  ana  ")).isEqualTo("ana");
        assertThat(AdminParams.normalizeQuery(null)).isEmpty();
        assertThat(AdminParams.normalizeQuery("x".repeat(300))).hasSize(AdminParams.MAX_QUERY_LENGTH);
    }

    @Test
    void theLinksAddOnlyWhatIsNotTheDefaultInAFixedOrderAndEncodeIt() {
        assertThat(AdminParams.url("/admin/requests", null, "", null)).isEqualTo("/admin/requests");
        assertThat(AdminParams.url("/admin/requests", null, "", 4L)).isEqualTo("/admin/requests?selected=4");
        assertThat(AdminParams.url("/admin/requests", "all", "ana+1 x", 4L))
                .isEqualTo("/admin/requests?filter=all&q=ana%2B1+x&selected=4");
    }

    @Test
    void theRedirectCarriesTheSameParametersAsAttributes() {
        RedirectAttributesModelMap redirect = new RedirectAttributesModelMap();
        assertThat(AdminParams.redirect("/admin/requests", null, "", 7L, redirect)).isEqualTo("redirect:/admin/requests");
        assertThat(redirect).containsOnlyKeys("selected");

        RedirectAttributesModelMap full = new RedirectAttributesModelMap();
        AdminParams.redirect("/admin/requests", "all", "ana", 7L, full);
        assertThat(full.keySet()).containsExactly("filter", "q", "selected");
    }
}

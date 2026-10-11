package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.service.CategoryRejectedException;
import com.misfinanzas.expensetracker.service.CategoryService;
import com.misfinanzas.expensetracker.service.CategoryService.CategoryOverview;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(CategoryController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
class CategoryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private CategoryService categoryService;

    private static Category category(long id, String name) {
        Category category = new Category(1L, name, name.toLowerCase(java.util.Locale.ROOT));
        ReflectionTestUtils.setField(category, "id", id);
        return category;
    }

    @Test
    void thePageListsEachCategoryWithItsTransactionCountAndBudget() throws Exception {
        when(categoryService.overview(1L)).thenReturn(List.of(
                new CategoryOverview(category(3, "Ocio"), 4, true),
                new CategoryOverview(category(4, "Ropa"), 0, false)));

        String html = mockMvc.perform(get("/categories").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("categories"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html)
                .contains("Ocio", "4 movimientos", "Con presupuesto", "Ropa", "Sin movimientos")
                .contains("action=\"/categories\"")
                .contains("action=\"/categories/3/rename\"", "action=\"/categories/4/rename\"")
                .contains("action=\"/categories/3/merge\"", "action=\"/categories/4/merge\"")
                .contains("name=\"_csrf\"");
        assertThat(html).as("only an unused category can be deleted")
                .contains("action=\"/categories/4/delete\"")
                .doesNotContain("action=\"/categories/3/delete\"")
                .contains("Para eliminarla, primero únela con otra categoría.");
        String mergeOcio = html.substring(html.indexOf("action=\"/categories/3/merge\""));
        mergeOcio = mergeOcio.substring(0, mergeOcio.indexOf("</form>"));
        assertThat(mergeOcio).as("the merge target list offers the other categories only")
                .contains("<option value=\"4\">Ropa</option>")
                .doesNotContain("<option value=\"3\"");
        assertThat(html).as("the merge confirmation states the budget rule")
                .contains("se conserva el de la categoría elegida y se elimina el de «Ocio»");
    }

    @Test
    void eachCategoryShowsItsSwatchAndAPickerOfTheTwelveColours() throws Exception {
        Category ocio = new Category(1L, "Ocio", "ocio", 5);
        ReflectionTestUtils.setField(ocio, "id", 3L);
        when(categoryService.overview(1L)).thenReturn(List.of(new CategoryOverview(ocio, 0, false)));

        String html = mockMvc.perform(get("/categories").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("class=\"category-swatch cat-swatch-5\"")
                .contains("action=\"/categories/3/color\"");
        String picker = html.substring(html.indexOf("action=\"/categories/3/color\""));
        picker = picker.substring(0, picker.indexOf("</form>"));
        for (int slot = 1; slot <= 12; slot++) {
            assertThat(picker).contains("value=\"" + slot + "\"").contains("cat-swatch-" + slot);
        }
        assertThat(picker).containsPattern("type=\"radio\" name=\"slot\" value=\"5\"[^>]*checked")
                .doesNotContainPattern("value=\"4\"[^>]*checked");
        assertThat(html).doesNotContain(" style=\"");
    }

    @Test
    void theColourChangeGoesThroughTheServiceForTheSignedInUser() throws Exception {
        when(categoryService.setColor(2L, 5L, 7)).thenReturn(category(5, "Ocio"));

        mockMvc.perform(post("/categories/5/color").with(csrf()).with(user(TestUsers.principal(2))).param("slot", "7"))
                .andExpect(redirectedUrl("/categories"))
                .andExpect(flash().attribute("notice", "categories.colorChanged"));

        verify(categoryService).setColor(2L, 5L, 7);
    }

    @Test
    void aColourChangeOnAnotherUsersCategoryIsA404() throws Exception {
        when(categoryService.setColor(1L, 99L, 7)).thenThrow(new NoSuchElementException("Category not found: 99"));

        mockMvc.perform(post("/categories/99/color").with(csrf()).with(user(TestUsers.principal(1))).param("slot", "7"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/categories/99/color").with(user(TestUsers.principal(1))).param("slot", "7"))
                .andExpect(status().isForbidden());
    }

    @Test
    void theOnlyCategoryCannotBeMergedIntoAnything() throws Exception {
        when(categoryService.overview(1L)).thenReturn(List.of(new CategoryOverview(category(3, "Ocio"), 1, false)));

        mockMvc.perform(get("/categories").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("action=\"/categories/3/merge\""))));
    }

    @Test
    void anEmptyListShowsAnEmptyState() throws Exception {
        mockMvc.perform(get("/categories").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Todavía no tienes categorías.")));
    }

    @Test
    void aFlashedRejectionIsShownWithItsArgument() throws Exception {
        mockMvc.perform(get("/categories").with(user(TestUsers.principal(1)))
                        .flashAttr("error", "categories.rename.conflict").flashAttr("errorArg", "Restaurantes"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "Ya existe la categoría «Restaurantes». Si quieres juntarlas, usa «Unir».")));
    }

    @Test
    void createRedirectsWithANotice() throws Exception {
        when(categoryService.create(1L, "Mascotas")).thenReturn(category(9, "Mascotas"));

        mockMvc.perform(post("/categories").with(csrf()).with(user(TestUsers.principal(1))).param("name", "Mascotas"))
                .andExpect(redirectedUrl("/categories"))
                .andExpect(flash().attribute("notice", "categories.created"))
                .andExpect(flash().attribute("noticeArg", "Mascotas"));
    }

    @Test
    void aDuplicateIsAFriendlyMessage_notAnError() throws Exception {
        when(categoryService.create(1L, "educacion"))
                .thenThrow(new CategoryRejectedException("categories.create.duplicate", "Educación"));

        mockMvc.perform(post("/categories").with(csrf()).with(user(TestUsers.principal(1))).param("name", "educacion"))
                .andExpect(redirectedUrl("/categories"))
                .andExpect(flash().attribute("error", "categories.create.duplicate"))
                .andExpect(flash().attribute("errorArg", "Educación"));
    }

    @Test
    void renameGoesThroughTheServiceForTheSignedInUser() throws Exception {
        when(categoryService.rename(2L, 5L, "Tiempo libre")).thenReturn(category(5, "Tiempo libre"));

        mockMvc.perform(post("/categories/5/rename").with(csrf()).with(user(TestUsers.principal(2)))
                        .param("name", "Tiempo libre"))
                .andExpect(redirectedUrl("/categories"))
                .andExpect(flash().attribute("notice", "categories.renamed"));

        verify(categoryService).rename(2L, 5L, "Tiempo libre");
    }

    @Test
    void aRenameOntoAnotherCategorySuggestsAMerge() throws Exception {
        when(categoryService.rename(1L, 5L, "restaurantes"))
                .thenThrow(new CategoryRejectedException("categories.rename.conflict", "Restaurantes"));

        mockMvc.perform(post("/categories/5/rename").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("name", "restaurantes"))
                .andExpect(redirectedUrl("/categories"))
                .andExpect(flash().attribute("error", "categories.rename.conflict"));
    }

    @Test
    void mergePassesSourceAndTarget() throws Exception {
        when(categoryService.merge(1L, 5L, 6L)).thenReturn(category(6, "Restaurantes"));

        mockMvc.perform(post("/categories/5/merge").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("targetId", "6"))
                .andExpect(redirectedUrl("/categories"))
                .andExpect(flash().attribute("notice", "categories.merged"))
                .andExpect(flash().attribute("noticeArg", "Restaurantes"));

        verify(categoryService).merge(1L, 5L, 6L);
    }

    @Test
    void deleteOfAUsedCategoryIsRefusedWithAMessage() throws Exception {
        doThrow(new CategoryRejectedException("categories.delete.inUse", "Ocio"))
                .when(categoryService).delete(1L, 5L);

        mockMvc.perform(post("/categories/5/delete").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(redirectedUrl("/categories"))
                .andExpect(flash().attribute("error", "categories.delete.inUse"));
    }

    @Test
    void deleteRedirectsWithANotice() throws Exception {
        mockMvc.perform(post("/categories/5/delete").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(redirectedUrl("/categories"))
                .andExpect(flash().attribute("notice", "categories.deleted"));

        verify(categoryService).delete(1L, 5L);
    }

    @Test
    void anIdThatIsNotTheUsersIsA404() throws Exception {
        doThrow(new NoSuchElementException("Category not found: 99")).when(categoryService).delete(1L, 99L);
        when(categoryService.rename(1L, 99L, "x")).thenThrow(new NoSuchElementException("Category not found: 99"));
        when(categoryService.merge(1L, 99L, 3L)).thenThrow(new NoSuchElementException("Category not found: 99"));

        mockMvc.perform(post("/categories/99/delete").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/categories/99/rename").with(csrf()).with(user(TestUsers.principal(1))).param("name", "x"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/categories/99/merge").with(csrf()).with(user(TestUsers.principal(1))).param("targetId", "3"))
                .andExpect(status().isNotFound());
    }

    @Test
    void everyWriteNeedsACsrfToken() throws Exception {
        for (String path : new String[] {"/categories", "/categories/5/rename", "/categories/5/merge",
                "/categories/5/delete"}) {
            mockMvc.perform(post(path).with(user(TestUsers.principal(1))).param("name", "x").param("targetId", "6"))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(categoryService);
    }

    @Test
    void aMergeWithoutATargetIsAMessage() throws Exception {
        when(categoryService.merge(1L, 5L, null))
                .thenThrow(new CategoryRejectedException("categories.merge.targetRequired", null));

        mockMvc.perform(post("/categories/5/merge").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(redirectedUrl("/categories"))
                .andExpect(flash().attribute("error", "categories.merge.targetRequired"));
        verify(categoryService, never()).delete(anyLong(), any());
    }

    // ---- default categories -----------------------------------------------------------------

    @Test
    void thePageOffersToAddTheMissingDefaultCategoriesWithAPostForm() throws Exception {
        when(categoryService.overview(1L)).thenReturn(List.of());

        String html = mockMvc.perform(get("/categories").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String form = html.substring(html.indexOf("action=\"/categories/defaults\""));
        form = form.substring(0, form.indexOf("</form>"));
        assertThat(form).contains("name=\"_csrf\"").contains("Agregar las predeterminadas");
        assertThat(html).containsPattern("<form[^>]+action=\"/categories/defaults\"\\s+method=\"post\"");
    }

    @Test
    void theButtonIsItalianForAnItalianBrowser() throws Exception {
        when(categoryService.overview(1L)).thenReturn(List.of());

        String html = mockMvc.perform(get("/categories").with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "it"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Aggiungi quelle predefinite");
    }

    @Test
    void addingTheDefaultsUsesTheRequestLanguageAndFlashesHowManyWereAdded() throws Exception {
        when(categoryService.addMissingDefaults(2L, Locale.ITALIAN)).thenReturn(3);

        mockMvc.perform(post("/categories/defaults").with(csrf()).with(user(TestUsers.principal(2)))
                        .header("Accept-Language", "it"))
                .andExpect(redirectedUrl("/categories"))
                .andExpect(flash().attribute("notice", "categories.defaultsAdded"))
                .andExpect(flash().attribute("noticeArg", 3));

        verify(categoryService).addMissingDefaults(2L, Locale.ITALIAN);
    }

    @Test
    void whenNoDefaultIsMissingTheMessageSaysSo() throws Exception {
        when(categoryService.addMissingDefaults(anyLong(), any())).thenReturn(0);

        mockMvc.perform(post("/categories/defaults").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(redirectedUrl("/categories"))
                .andExpect(flash().attribute("notice", "categories.defaultsNone"));
    }

    @Test
    void theFlashedCountIsRenderedInTheUsersLanguage() throws Exception {
        when(categoryService.overview(1L)).thenReturn(List.of());

        String spanish = mockMvc.perform(get("/categories").with(user(TestUsers.principal(1)))
                        .flashAttr("notice", "categories.defaultsAdded").flashAttr("noticeArg", 3))
                .andReturn().getResponse().getContentAsString();
        String italianNone = mockMvc.perform(get("/categories").with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "it").flashAttr("notice", "categories.defaultsNone"))
                .andReturn().getResponse().getContentAsString();

        assertThat(spanish).contains("Se agregaron 3 categorías predeterminadas.");
        assertThat(italianNone).contains("Hai già tutte le categorie predefinite.");
    }

    @Test
    void addingTheDefaultsNeedsACsrfToken() throws Exception {
        mockMvc.perform(post("/categories/defaults").with(user(TestUsers.principal(1))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(categoryService);
    }
}

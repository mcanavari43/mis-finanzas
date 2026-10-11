package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.service.CategoryRejectedException;
import com.misfinanzas.expensetracker.service.CategoryService;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Locale;
import java.util.NoSuchElementException;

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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
    void theColourChangeGoesThroughTheServiceForTheSignedInUser() throws Exception {
        when(categoryService.setColor(2L, 5L, 7)).thenReturn(category(5, "Ocio"));

        mockMvc.perform(post("/categories/5/color").with(csrf()).with(user(TestUsers.principal(2))).param("slot", "7"))
                .andExpect(redirectedUrl("/customize"))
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
    void createRedirectsWithANotice() throws Exception {
        when(categoryService.create(1L, "Mascotas")).thenReturn(category(9, "Mascotas"));

        mockMvc.perform(post("/categories").with(csrf()).with(user(TestUsers.principal(1))).param("name", "Mascotas"))
                .andExpect(redirectedUrl("/customize"))
                .andExpect(flash().attribute("notice", "categories.created"))
                .andExpect(flash().attribute("noticeArg", "Mascotas"));
    }

    @Test
    void aDuplicateIsAFriendlyMessage_notAnError() throws Exception {
        when(categoryService.create(1L, "educacion"))
                .thenThrow(new CategoryRejectedException("categories.create.duplicate", "Educación"));

        mockMvc.perform(post("/categories").with(csrf()).with(user(TestUsers.principal(1))).param("name", "educacion"))
                .andExpect(redirectedUrl("/customize"))
                .andExpect(flash().attribute("error", "categories.create.duplicate"))
                .andExpect(flash().attribute("errorArg", "Educación"));
    }

    @Test
    void renameGoesThroughTheServiceForTheSignedInUser() throws Exception {
        when(categoryService.rename(2L, 5L, "Tiempo libre")).thenReturn(category(5, "Tiempo libre"));

        mockMvc.perform(post("/categories/5/rename").with(csrf()).with(user(TestUsers.principal(2)))
                        .param("name", "Tiempo libre"))
                .andExpect(redirectedUrl("/customize"))
                .andExpect(flash().attribute("notice", "categories.renamed"));

        verify(categoryService).rename(2L, 5L, "Tiempo libre");
    }

    @Test
    void aRenameOntoAnotherCategorySuggestsAMerge() throws Exception {
        when(categoryService.rename(1L, 5L, "restaurantes"))
                .thenThrow(new CategoryRejectedException("categories.rename.conflict", "Restaurantes"));

        mockMvc.perform(post("/categories/5/rename").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("name", "restaurantes"))
                .andExpect(redirectedUrl("/customize"))
                .andExpect(flash().attribute("error", "categories.rename.conflict"));
    }

    @Test
    void mergePassesSourceAndTarget() throws Exception {
        when(categoryService.merge(1L, 5L, 6L)).thenReturn(category(6, "Restaurantes"));

        mockMvc.perform(post("/categories/5/merge").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("targetId", "6"))
                .andExpect(redirectedUrl("/customize"))
                .andExpect(flash().attribute("notice", "categories.merged"))
                .andExpect(flash().attribute("noticeArg", "Restaurantes"));

        verify(categoryService).merge(1L, 5L, 6L);
    }

    @Test
    void deleteOfAUsedCategoryIsRefusedWithAMessage() throws Exception {
        doThrow(new CategoryRejectedException("categories.delete.inUse", "Ocio"))
                .when(categoryService).delete(1L, 5L);

        mockMvc.perform(post("/categories/5/delete").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(redirectedUrl("/customize"))
                .andExpect(flash().attribute("error", "categories.delete.inUse"));
    }

    @Test
    void deleteRedirectsWithANotice() throws Exception {
        mockMvc.perform(post("/categories/5/delete").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(redirectedUrl("/customize"))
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
                .andExpect(redirectedUrl("/customize"))
                .andExpect(flash().attribute("error", "categories.merge.targetRequired"));
        verify(categoryService, never()).delete(anyLong(), any());
    }

    // ---- default categories -----------------------------------------------------------------

    @Test
    void addingTheDefaultsUsesTheRequestLanguageAndFlashesHowManyWereAdded() throws Exception {
        when(categoryService.addMissingDefaults(2L, Locale.ITALIAN)).thenReturn(3);

        mockMvc.perform(post("/categories/defaults").with(csrf()).with(user(TestUsers.principal(2)))
                        .header("Accept-Language", "it"))
                .andExpect(redirectedUrl("/customize"))
                .andExpect(flash().attribute("notice", "categories.defaultsAdded"))
                .andExpect(flash().attribute("noticeArg", 3));

        verify(categoryService).addMissingDefaults(2L, Locale.ITALIAN);
    }

    @Test
    void whenNoDefaultIsMissingTheMessageSaysSo() throws Exception {
        when(categoryService.addMissingDefaults(anyLong(), any())).thenReturn(0);

        mockMvc.perform(post("/categories/defaults").with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(redirectedUrl("/customize"))
                .andExpect(flash().attribute("notice", "categories.defaultsNone"));
    }

    @Test
    void addingTheDefaultsNeedsACsrfToken() throws Exception {
        mockMvc.perform(post("/categories/defaults").with(user(TestUsers.principal(1))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(categoryService);
    }

    @Test
    void theOldPageRedirectsToCustomize() throws Exception {
        mockMvc.perform(get("/categories").with(user(TestUsers.principal(1))))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("/customize"));
    }
}

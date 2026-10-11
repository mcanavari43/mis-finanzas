package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.CategoryRejectedException;
import com.misfinanzas.expensetracker.service.CategoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Locale;
import java.util.function.Supplier;

/**
 * The signed-in user's categories: list them with their usage and colour, and create, rename, recolour,
 * merge or delete one, or add the default categories they are missing.
 * Plain POST forms (CSRF tokens rendered by th:action), each answered with a redirect back to the page and a
 * flashed notice or explanation. An id that is not the user's is a 404. Like the settings page it links from,
 * the page is absent in the demo profile (the routes answer 404).
 */
@Controller
@Profile("!demo")
@RequestMapping("/categories")
public class CategoryController {

    private static final Logger log = LoggerFactory.getLogger(CategoryController.class);
    private static final String PAGE = "redirect:/categories";

    private final CategoryService categoryService;

    public CategoryController(CategoryService categoryService) {
        this.categoryService = categoryService;
    }

    @GetMapping
    public String list(@CurrentUserId long userId, Model model) {
        model.addAttribute("rows", categoryService.overview(userId));
        return "categories";
    }

    @PostMapping
    public String create(@CurrentUserId long userId, @RequestParam(required = false) String name,
                         RedirectAttributes redirect) {
        return apply(redirect, "categories.created", () -> categoryService.create(userId, name));
    }

    /** Adds the default categories (in the request's language) that the user does not have yet. */
    @PostMapping("/defaults")
    public String addDefaults(@CurrentUserId long userId, Locale locale, RedirectAttributes redirect) {
        int added = categoryService.addMissingDefaults(userId, locale);
        redirect.addFlashAttribute("notice", added > 0 ? "categories.defaultsAdded" : "categories.defaultsNone");
        redirect.addFlashAttribute("noticeArg", added > 0 ? added : null);
        log.info("Default categories added: {}", added);
        return PAGE;
    }

    @PostMapping("/{id}/rename")
    public String rename(@CurrentUserId long userId, @PathVariable Long id,
                         @RequestParam(required = false) String name, RedirectAttributes redirect) {
        return apply(redirect, "categories.renamed", () -> categoryService.rename(userId, id, name));
    }

    @PostMapping("/{id}/merge")
    public String merge(@CurrentUserId long userId, @PathVariable Long id,
                        @RequestParam(required = false) Long targetId, RedirectAttributes redirect) {
        return apply(redirect, "categories.merged", () -> categoryService.merge(userId, id, targetId));
    }

    @PostMapping("/{id}/color")
    public String color(@CurrentUserId long userId, @PathVariable Long id,
                        @RequestParam(required = false) Integer slot, RedirectAttributes redirect) {
        return apply(redirect, "categories.colorChanged", () -> categoryService.setColor(userId, id, slot));
    }

    @PostMapping("/{id}/delete")
    public String delete(@CurrentUserId long userId, @PathVariable Long id, RedirectAttributes redirect) {
        return apply(redirect, "categories.deleted", () -> {
            categoryService.delete(userId, id);
            return null;
        });
    }

    /** Runs a change and flashes its outcome; a rejection becomes a message, a foreign id stays a 404. */
    private static String apply(RedirectAttributes redirect, String noticeKey, Supplier<Category> change) {
        try {
            Category result = change.get();
            redirect.addFlashAttribute("notice", noticeKey);
            redirect.addFlashAttribute("noticeArg", result != null ? result.getDisplayName() : null);
            log.info("Category change applied: {}", noticeKey);
        } catch (CategoryRejectedException e) {
            log.info("Category change refused: {}", e.getMessageKey());
            redirect.addFlashAttribute("error", e.getMessageKey());
            redirect.addFlashAttribute("errorArg", e.getArgument());
        }
        return PAGE;
    }
}

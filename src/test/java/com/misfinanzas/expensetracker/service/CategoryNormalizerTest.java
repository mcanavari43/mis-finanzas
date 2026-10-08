package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CategoryNormalizerTest {

    @Mock
    private CategoryRepository categoryRepository;

    @Test
    void normalize_lowercasesTrimsCollapsesWhitespaceAndStripsDiacritics() {
        assertThat(CategoryNormalizer.normalize("  Supermercado  ")).isEqualTo("supermercado");
        assertThat(CategoryNormalizer.normalize("SÚPERMERCADO")).isEqualTo("supermercado");
        assertThat(CategoryNormalizer.normalize("Super   Mercado")).isEqualTo("super mercado");
    }

    @Test
    void resolve_silentlyReusesExistingCategory_whenNormalizedKeyMatches() {
        Category existing = new Category("Supermercado", "supermercado");
        when(categoryRepository.findByNormalizedKey("supermercado")).thenReturn(Optional.of(existing));
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        Category resolved = normalizer.resolve("SÚPERMERCADO ");

        assertThat(resolved).isSameAs(existing);
        verify(categoryRepository, never()).save(any());
    }

    @Test
    void resolve_createsAndPersistsNewCategory_whenNoNormalizedKeyMatch() {
        when(categoryRepository.findByNormalizedKey("farmacia")).thenReturn(Optional.empty());
        Category saved = new Category("Farmacia", "farmacia");
        when(categoryRepository.save(any())).thenReturn(saved);
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        Category resolved = normalizer.resolve("Farmacia");

        assertThat(resolved).isSameAs(saved);
        verify(categoryRepository).save(any());
    }

    @Test
    void normalize_preservesNTildeAsDistinctLetter_doesNotCollapseIntoPlainN() {
        assertThat(CategoryNormalizer.normalize("Baño")).isNotEqualTo(CategoryNormalizer.normalize("Bano"));
    }

    @Test
    void normalize_stillCollapsesAccentOnlyVariants_ontoSameKey() {
        assertThat(CategoryNormalizer.normalize("Café")).isEqualTo(CategoryNormalizer.normalize("Cafe"));
    }

    @Test
    void resolve_createsNewCategory_withTrimmedDisplayName() {
        when(categoryRepository.findByNormalizedKey("farmacia")).thenReturn(Optional.empty());
        when(categoryRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        Category resolved = normalizer.resolve("  Farmacia  ");

        assertThat(resolved.getDisplayName()).isEqualTo("Farmacia");
    }

    @Test
    void resolve_keepsDissimilarCategoriesDistinct_noCrossMerge() {
        when(categoryRepository.findByNormalizedKey("farmacia")).thenReturn(Optional.empty());
        when(categoryRepository.findByNormalizedKey("ferreteria")).thenReturn(Optional.empty());
        when(categoryRepository.save(any()))
                .thenReturn(new Category("Farmacia", "farmacia"))
                .thenReturn(new Category("Ferreteria", "ferreteria"));
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        Category farmacia = normalizer.resolve("Farmacia");
        Category ferreteria = normalizer.resolve("Ferreteria");

        assertThat(farmacia.getNormalizedKey()).isNotEqualTo(ferreteria.getNormalizedKey());
        verify(categoryRepository, org.mockito.Mockito.times(2)).save(any());
    }
}

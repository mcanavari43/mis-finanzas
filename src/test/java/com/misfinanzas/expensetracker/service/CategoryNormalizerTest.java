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

    private static final long USER = 7L;
    private static final long OTHER = 8L;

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
        Category existing = new Category(USER, "Supermercado", "supermercado");
        when(categoryRepository.findByUserIdAndNormalizedKey(USER, "supermercado")).thenReturn(Optional.of(existing));
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        Category resolved = normalizer.resolve(USER, "SÚPERMERCADO ");

        assertThat(resolved).isSameAs(existing);
        verify(categoryRepository, never()).save(any());
    }

    @Test
    void resolve_createsAndPersistsNewCategory_whenNoNormalizedKeyMatch() {
        when(categoryRepository.findByUserIdAndNormalizedKey(USER, "farmacia")).thenReturn(Optional.empty());
        Category saved = new Category(USER, "Farmacia", "farmacia");
        when(categoryRepository.save(any())).thenReturn(saved);
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        Category resolved = normalizer.resolve(USER, "Farmacia");

        assertThat(resolved).isSameAs(saved);
        verify(categoryRepository).save(any());
    }

    @Test
    void resolve_givesANewCategoryTheUsersLeastUsedColourSlot() {
        when(categoryRepository.findByUserIdAndNormalizedKey(USER, "farmacia")).thenReturn(Optional.empty());
        when(categoryRepository.countColorSlots(USER)).thenReturn(java.util.List.of(
                slotUsage(1, 2), slotUsage(2, 1), slotUsage(3, 1)));
        when(categoryRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        assertThat(normalizer.resolve(USER, "Farmacia").getColorSlot()).isEqualTo(4);
    }

    private static CategoryRepository.SlotUsage slotUsage(int slot, long count) {
        return new CategoryRepository.SlotUsage() {
            @Override
            public Integer getSlot() {
                return slot;
            }

            @Override
            public Long getCount() {
                return count;
            }
        };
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
        when(categoryRepository.findByUserIdAndNormalizedKey(USER, "farmacia")).thenReturn(Optional.empty());
        when(categoryRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        Category resolved = normalizer.resolve(USER, "  Farmacia  ");

        assertThat(resolved.getDisplayName()).isEqualTo("Farmacia");
    }

    @Test
    void resolve_keepsDissimilarCategoriesDistinct_noCrossMerge() {
        when(categoryRepository.findByUserIdAndNormalizedKey(USER, "farmacia")).thenReturn(Optional.empty());
        when(categoryRepository.findByUserIdAndNormalizedKey(USER, "ferreteria")).thenReturn(Optional.empty());
        when(categoryRepository.save(any()))
                .thenReturn(new Category(USER, "Farmacia", "farmacia"))
                .thenReturn(new Category(USER, "Ferreteria", "ferreteria"));
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        Category farmacia = normalizer.resolve(USER, "Farmacia");
        Category ferreteria = normalizer.resolve(USER, "Ferreteria");

        assertThat(farmacia.getNormalizedKey()).isNotEqualTo(ferreteria.getNormalizedKey());
        verify(categoryRepository, org.mockito.Mockito.times(2)).save(any());
    }

    @Test
    void resolve_isPerUser_anotherUsersCategoryWithTheSameKeyIsNotReused() {
        Category usersSupermercado = new Category(USER, "Supermercado", "supermercado");
        when(categoryRepository.findByUserIdAndNormalizedKey(USER, "supermercado"))
                .thenReturn(Optional.of(usersSupermercado));
        when(categoryRepository.findByUserIdAndNormalizedKey(OTHER, "supermercado")).thenReturn(Optional.empty());
        when(categoryRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        Category mine = normalizer.resolve(USER, "Supermercado");
        Category theirs = normalizer.resolve(OTHER, "Supermercado");

        assertThat(mine).isSameAs(usersSupermercado);
        assertThat(theirs).isNotSameAs(usersSupermercado);
        assertThat(theirs.getUserId()).isEqualTo(OTHER);
        assertThat(theirs.getNormalizedKey()).isEqualTo("supermercado");
    }

    @Test
    void names_listsTheUsersCategoryDisplayNamesInOrder() {
        when(categoryRepository.findByUserIdOrderByDisplayNameAsc(OTHER)).thenReturn(java.util.List.of(
                new Category(OTHER, "Ocio", "ocio"), new Category(OTHER, "Zapatos", "zapatos")));
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        assertThat(normalizer.names(OTHER)).containsExactly("Ocio", "Zapatos");
    }

    @Test
    void find_returnsTheUsersCategory_andTreatsAForeignOrUnknownIdAsNotFound() {
        Category mine = new Category(USER, "Ocio", "ocio");
        when(categoryRepository.findByIdAndUserId(3L, USER)).thenReturn(Optional.of(mine));
        when(categoryRepository.findByIdAndUserId(4L, USER)).thenReturn(Optional.empty()); // OTHER's, or missing
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        assertThat(normalizer.find(USER, 3L)).isSameAs(mine);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> normalizer.find(USER, 4L))
                .isInstanceOf(java.util.NoSuchElementException.class);
    }

    @Test
    void existing_findsACategoryByNormalizedName_withoutCreatingOne() {
        Category mine = new Category(USER, "Supermercado", "supermercado");
        when(categoryRepository.findByUserIdAndNormalizedKey(USER, "supermercado")).thenReturn(Optional.of(mine));
        when(categoryRepository.findByUserIdAndNormalizedKey(USER, "farmacia")).thenReturn(Optional.empty());
        CategoryNormalizer normalizer = new CategoryNormalizer(categoryRepository);

        assertThat(normalizer.existing(USER, " SÚPERMERCADO")).contains(mine);
        assertThat(normalizer.existing(USER, "Farmacia")).isEmpty();
        assertThat(normalizer.existing(USER, "  ")).isEmpty();
        assertThat(normalizer.existing(USER, null)).isEmpty();
        verify(categoryRepository, never()).save(any());
    }
}

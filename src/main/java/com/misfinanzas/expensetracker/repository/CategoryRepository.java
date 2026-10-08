package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.Category;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CategoryRepository extends JpaRepository<Category, Long> {

    Optional<Category> findByNormalizedKey(String normalizedKey);

    List<Category> findAllByOrderByDisplayNameAsc();
}

package dev.springlens.sample.repository;

import dev.springlens.sample.entity.Product;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Product repository.
 */
@Repository
public interface ProductRepository extends JpaRepository<Product, Long> {
	Optional<Product> findBySku(String sku);

	List<Product> findByCategory(String category);

	@Query("SELECT p FROM Product p WHERE p.price > :minPrice ORDER BY p.price DESC")
	List<Product> findExpensiveProducts(Double minPrice);
}

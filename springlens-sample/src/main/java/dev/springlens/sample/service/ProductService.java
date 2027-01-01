package dev.springlens.sample.service;

import dev.springlens.sample.entity.Product;
import dev.springlens.sample.entity.User;
import dev.springlens.sample.repository.ProductRepository;
import dev.springlens.sample.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Product service for testing SpringLens tracing and N+1 detection.
 *
 * Note: getProductsWithOwnerNames() intentionally triggers N+1 queries
 * to demonstrate SpringLens N+1 detection capability.
 */
@Service
@Transactional
public class ProductService {

	private static final Logger logger = LoggerFactory.getLogger(ProductService.class);

	private final ProductRepository productRepository;
	private final UserRepository userRepository;

	public ProductService(ProductRepository productRepository, UserRepository userRepository) {
		this.productRepository = productRepository;
		this.userRepository = userRepository;
	}

	public Product createProduct(String name, String sku, String category, Double price, Integer quantity, Long ownerId) {
		logger.info("Creating product: {} ({})", name, sku);
		User owner = userRepository.findById(ownerId)
			.orElseThrow(() -> new IllegalArgumentException("Owner not found"));
		Product product = new Product(name, sku, category, price, quantity, owner);
		return productRepository.save(product);
	}

	public Optional<Product> getProductBySku(String sku) {
		logger.debug("Fetching product by SKU: {}", sku);
		return productRepository.findBySku(sku);
	}

	public List<Product> getProductsByCategory(String category) {
		logger.debug("Fetching products by category: {}", category);
		return productRepository.findByCategory(category);
	}

	public List<Product> getExpensiveProducts(Double minPrice) {
		logger.info("Fetching expensive products (price >= {})", minPrice);
		return productRepository.findExpensiveProducts(minPrice);
	}

	public List<String> getProductsWithOwnerNames() {
		logger.info("Fetching products with owner names (N+1 demonstration)");
		// This triggers N+1: one query for all products, then one query per product to fetch owner
		return productRepository.findAll().stream()
			.map(product -> product.getName() + " (Owner: " + product.getOwner().getName() + ")")
			.collect(Collectors.toList());
	}

	public Product updateProductPrice(Long productId, Double newPrice) {
		logger.info("Updating product {} price to {}", productId, newPrice);
		Product product = productRepository.findById(productId)
			.orElseThrow(() -> new IllegalArgumentException("Product not found"));
		product.setPrice(newPrice);
		return productRepository.save(product);
	}

	public void deleteProduct(Long productId) {
		logger.info("Deleting product: {}", productId);
		productRepository.deleteById(productId);
	}
}

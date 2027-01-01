package dev.springlens.sample.controller;

import dev.springlens.sample.entity.Product;
import dev.springlens.sample.service.ProductService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Optional;

/**
 * Product REST controller for testing SpringLens endpoint tracing and N+1 detection.
 */
@RestController
@RequestMapping("/api/products")
public class ProductController {

	private final ProductService productService;

	public ProductController(ProductService productService) {
		this.productService = productService;
	}

	@PostMapping
	public ResponseEntity<Product> createProduct(
		@RequestParam String name,
		@RequestParam String sku,
		@RequestParam String category,
		@RequestParam Double price,
		@RequestParam Integer quantity,
		@RequestParam Long ownerId) {
		Product product = productService.createProduct(name, sku, category, price, quantity, ownerId);
		return ResponseEntity.ok(product);
	}

	@GetMapping("/search")
	public ResponseEntity<Optional<Product>> getProductBySku(@RequestParam String sku) {
		return ResponseEntity.ok(productService.getProductBySku(sku));
	}

	@GetMapping("/category")
	public ResponseEntity<List<Product>> getProductsByCategory(@RequestParam String category) {
		return ResponseEntity.ok(productService.getProductsByCategory(category));
	}

	@GetMapping("/expensive")
	public ResponseEntity<List<Product>> getExpensiveProducts(@RequestParam Double minPrice) {
		return ResponseEntity.ok(productService.getExpensiveProducts(minPrice));
	}

	@GetMapping("/with-owners")
	public ResponseEntity<List<String>> getProductsWithOwnerNames() {
		return ResponseEntity.ok(productService.getProductsWithOwnerNames());
	}

	@PatchMapping("/{productId}/price")
	public ResponseEntity<Product> updateProductPrice(
		@PathVariable Long productId,
		@RequestParam Double newPrice) {
		Product product = productService.updateProductPrice(productId, newPrice);
		return ResponseEntity.ok(product);
	}

	@DeleteMapping("/{productId}")
	public ResponseEntity<Void> deleteProduct(@PathVariable Long productId) {
		productService.deleteProduct(productId);
		return ResponseEntity.noContent().build();
	}
}

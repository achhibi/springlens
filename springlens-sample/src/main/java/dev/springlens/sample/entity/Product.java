package dev.springlens.sample.entity;

import jakarta.persistence.*;

/**
 * Product entity for testing SpringLens schema inspection and N+1 detection.
 */
@Entity
@Table(name = "products", indexes = {
	@Index(name = "idx_sku", columnList = "sku", unique = true),
	@Index(name = "idx_category", columnList = "category"),
	@Index(name = "idx_price", columnList = "price")
})
public class Product {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private String name;

	@Column(nullable = false, unique = true)
	private String sku;

	@Column(nullable = false)
	private String category;

	@Column(nullable = false)
	private Double price;

	@Column(nullable = false)
	private Integer quantity;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "owner_id", nullable = false)
	private User owner;

	public Product() {
	}

	public Product(String name, String sku, String category, Double price, Integer quantity, User owner) {
		this.name = name;
		this.sku = sku;
		this.category = category;
		this.price = price;
		this.quantity = quantity;
		this.owner = owner;
	}

	public Long getId() {
		return id;
	}

	public void setId(Long id) {
		this.id = id;
	}

	public String getName() {
		return name;
	}

	public void setName(String name) {
		this.name = name;
	}

	public String getSku() {
		return sku;
	}

	public void setSku(String sku) {
		this.sku = sku;
	}

	public String getCategory() {
		return category;
	}

	public void setCategory(String category) {
		this.category = category;
	}

	public Double getPrice() {
		return price;
	}

	public void setPrice(Double price) {
		this.price = price;
	}

	public Integer getQuantity() {
		return quantity;
	}

	public void setQuantity(Integer quantity) {
		this.quantity = quantity;
	}

	public User getOwner() {
		return owner;
	}

	public void setOwner(User owner) {
		this.owner = owner;
	}
}

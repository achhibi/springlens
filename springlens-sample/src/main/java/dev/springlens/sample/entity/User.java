package dev.springlens.sample.entity;

import jakarta.persistence.*;

/**
 * User entity for testing SpringLens schema inspection.
 */
@Entity
@Table(name = "users", indexes = {
	@Index(name = "idx_email", columnList = "email", unique = true),
	@Index(name = "idx_status", columnList = "status")
})
public class User {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private String name;

	@Column(nullable = false, unique = true)
	private String email;

	@Column(nullable = false)
	private String status; // ACTIVE, INACTIVE, SUSPENDED

	@Column(name = "created_at", nullable = false)
	private Long createdAt;

	public User() {
	}

	public User(String name, String email, String status) {
		this.name = name;
		this.email = email;
		this.status = status;
		this.createdAt = System.currentTimeMillis();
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

	public String getEmail() {
		return email;
	}

	public void setEmail(String email) {
		this.email = email;
	}

	public String getStatus() {
		return status;
	}

	public void setStatus(String status) {
		this.status = status;
	}

	public Long getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Long createdAt) {
		this.createdAt = createdAt;
	}
}

package dev.springlens.sample.controller;

import dev.springlens.sample.entity.User;
import dev.springlens.sample.service.UserService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Optional;

/**
 * User REST controller for testing SpringLens endpoint tracing.
 */
@RestController
@RequestMapping("/api/users")
public class UserController {

	private final UserService userService;

	public UserController(UserService userService) {
		this.userService = userService;
	}

	@PostMapping
	public ResponseEntity<User> createUser(
		@RequestParam String name,
		@RequestParam String email,
		@RequestParam(defaultValue = "ACTIVE") String status) {
		User user = userService.createUser(name, email, status);
		return ResponseEntity.ok(user);
	}

	@GetMapping("/search")
	public ResponseEntity<Optional<User>> getUserByEmail(@RequestParam String email) {
		return ResponseEntity.ok(userService.getUserByEmail(email));
	}

	@GetMapping
	public ResponseEntity<List<User>> getAllUsers() {
		return ResponseEntity.ok(userService.getAllUsers());
	}

	@PatchMapping("/{userId}/status")
	public ResponseEntity<User> updateUserStatus(
		@PathVariable Long userId,
		@RequestParam String status) {
		User user = userService.updateUserStatus(userId, status);
		return ResponseEntity.ok(user);
	}

	@DeleteMapping("/{userId}")
	public ResponseEntity<Void> deleteUser(@PathVariable Long userId) {
		userService.deleteUser(userId);
		return ResponseEntity.noContent().build();
	}
}

package dev.springlens.sample.service;

import dev.springlens.sample.entity.User;
import dev.springlens.sample.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * User service for testing SpringLens tracing.
 */
@Service
@Transactional
public class UserService {

	private static final Logger logger = LoggerFactory.getLogger(UserService.class);

	private final UserRepository userRepository;

	public UserService(UserRepository userRepository) {
		this.userRepository = userRepository;
	}

	public User createUser(String name, String email, String status) {
		logger.info("Creating user: {}", email);
		User user = new User(name, email, status);
		return userRepository.save(user);
	}

	public Optional<User> getUserByEmail(String email) {
		logger.debug("Fetching user by email: {}", email);
		return userRepository.findByEmail(email);
	}

	public List<User> getAllUsers() {
		logger.debug("Fetching all users");
		return userRepository.findAll();
	}

	public User updateUserStatus(Long userId, String newStatus) {
		logger.info("Updating user {} status to {}", userId, newStatus);
		User user = userRepository.findById(userId)
			.orElseThrow(() -> new IllegalArgumentException("User not found"));
		user.setStatus(newStatus);
		return userRepository.save(user);
	}

	public void deleteUser(Long userId) {
		logger.info("Deleting user: {}", userId);
		userRepository.deleteById(userId);
	}
}

package com.zingzing.pharmacy.repository;

import com.zingzing.pharmacy.model.Role;
import com.zingzing.pharmacy.model.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmailIgnoreCase(String email);

    boolean existsByEmailIgnoreCase(String email);

    long countByRoleAndEnabledTrue(Role role);

    List<User> findAllByOrderByCreatedAtAsc();
}

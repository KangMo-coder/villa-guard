package com.villaguard.user;

import java.util.Optional;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {

	Optional<User> findByLoginId(String loginId);

	/** /api/me: 세대·건물까지 한 번에 불러온다 */
	@EntityGraph(attributePaths = { "unit", "unit.building" })
	@Query("select u from User u where u.id = :id")
	Optional<User> findWithUnitById(@Param("id") Long id);

}

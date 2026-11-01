package com.villaguard.event;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 이벤트 저장소. Event는 AssignedIdEntity라서 새 객체를 save하면 항상 INSERT이고,
 * 같은 id가 있으면 덮어쓰지 않고 PK 중복 예외가 난다 (contracts 1.4).
 */
public interface EventRepository extends JpaRepository<Event, String> {

}

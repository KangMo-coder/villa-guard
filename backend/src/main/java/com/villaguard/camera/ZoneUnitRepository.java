package com.villaguard.camera;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.villaguard.user.UnitRef;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ZoneUnitRepository extends JpaRepository<ZoneUnit, ZoneUnitId> {

	/** 여러 영역의 대상 세대를 한 번에 (목록 응답의 units). 세대 이름까지 불러온다 */
	@Query("select zu from ZoneUnit zu join fetch zu.unit where zu.id.zoneId in :zoneIds order by zu.id.unitId")
	List<ZoneUnit> findWithUnitByZoneIdIn(@Param("zoneIds") Collection<String> zoneIds);

	/** 영역의 대상 세대를 모두 지운다 (A06 수정: 지우고 새로 넣어 통째로 교체) */
	@Modifying(flushAutomatically = true, clearAutomatically = false)
	@Query("delete from ZoneUnit zu where zu.id.zoneId = :zoneId")
	int deleteByZoneId(@Param("zoneId") String zoneId);

	/** 영역 id → 대상 세대 목록. 매핑이 없는 영역(공용)은 맵에 없으므로 getOrDefault(id, List.of())로 읽는다 */
	default Map<String, List<UnitRef>> findUnitRefsByZoneIds(Collection<String> zoneIds) {
		if (zoneIds.isEmpty()) {
			return Map.of();
		}
		return findWithUnitByZoneIdIn(zoneIds).stream()
			.collect(Collectors.groupingBy((zu) -> zu.getId().getZoneId(), LinkedHashMap::new,
					Collectors.mapping((zu) -> UnitRef.from(zu.getUnit()), Collectors.toList())));
	}

}

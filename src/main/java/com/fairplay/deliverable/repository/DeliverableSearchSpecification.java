package com.fairplay.deliverable.repository;

import com.fairplay.deliverable.dto.DeliverableSearchRequest;
import com.fairplay.deliverable.entity.Deliverable;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.Locale;
import org.springframework.data.jpa.domain.Specification;

public final class DeliverableSearchSpecification {
    private DeliverableSearchSpecification() {}

    public static Specification<Deliverable> matching(Long teamId, Long taskId, DeliverableSearchRequest search) {
        return (root, query, builder) -> {
            var conditions = new ArrayList<Predicate>();
            conditions.add(builder.equal(root.get("teamId"), teamId));
            if (taskId != null) conditions.add(builder.equal(root.get("taskId"), taskId));
            if (search.isUnlinkedOnly()) conditions.add(builder.isNull(root.get("taskId")));
            if (search.type() != null) conditions.add(builder.equal(root.get("type"), search.type()));
            if (search.category() != null) conditions.add(builder.equal(root.get("category"), search.category()));
            if (search.authorId() != null) conditions.add(builder.equal(root.get("authorId"), search.authorId()));
            if (search.q() != null && !search.q().isBlank()) {
                String escapedQuery = search.q().strip().toLowerCase(Locale.ROOT)
                        .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
                String pattern = "%" + escapedQuery + "%";
                conditions.add(builder.or(builder.like(builder.lower(root.get("title")), pattern, '\\'),
                        builder.like(builder.lower(root.get("originalFilename")), pattern, '\\')));
            }
            return builder.and(conditions.toArray(Predicate[]::new));
        };
    }
}

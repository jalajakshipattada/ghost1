package com.ghostcommunity.backend.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "weird_stories")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class WeirdStory {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = 120)
    private String title;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "starter_id", nullable = false)
    private User starter;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "college_id", nullable = false)
    private College college;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "section_id")
    private Section section;

    @Column(name = "message_id")
    private Long messageId;

    @Column(name = "target_words", nullable = false)
    @Builder.Default
    private Integer targetWords = 200;

    @Column(name = "max_turn_words", nullable = false)
    @Builder.Default
    private Integer maxTurnWords = 8;

    @Column(name = "total_words", nullable = false)
    @Builder.Default
    private Integer totalWords = 0;

    @Column(name = "is_completed", nullable = false)
    @Builder.Default
    private Boolean completed = false;

    @OneToMany(mappedBy = "story", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("partNumber ASC")
    @Builder.Default
    private List<WeirdStoryPart> parts = new ArrayList<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        if (targetWords == null) targetWords = 200;
        if (maxTurnWords == null) maxTurnWords = 8;
        if (totalWords == null) totalWords = 0;
        if (completed == null) completed = false;
    }
}

package com.yang.armops.scenes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.Generated;

import java.time.Instant;

@Entity
@Table(name = "scenes")
@Getter
@Setter
@NoArgsConstructor
public class Scene {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;

    private String description;

    /** JSON of {@link SceneData}. */
    @Lob
    private String data;

    /** JSON list of {@link SceneDto.SceneFile}: meshes uploaded to this scene. */
    @Lob
    private String files;

    /** Prefix in object storage: scenes/&lt;uuid&gt;/ */
    private String storageKey;

    private Long createdBy;

    @Generated
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    private Instant updatedAt;
}

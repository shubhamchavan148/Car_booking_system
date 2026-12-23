package com.example.CBS.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;

@Entity
@Table(name = "drivers")
@PrimaryKeyJoinColumn(name = "user_id")
@Data
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true, exclude = "cab")
@ToString(callSuper = true, exclude = "cab")
public class Driver extends User {
    private String licenseNumber;

    @Version
    private Long version;

    private Double rating = 0.0;
    private Integer numberOfRatings = 0;

    @JsonIgnore
    @OneToOne(mappedBy = "driver", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    private Cab cab;

    @Embedded
    @AttributeOverrides({
            @AttributeOverride(name = "latitude", column = @Column(name = "current_latitude")),
            @AttributeOverride(name = "longitude", column = @Column(name = "current_longitude")),
            @AttributeOverride(name = "address", column = @Column(name = "current_address"))
    })
    private Location currentLocation;

    @Column(nullable = false)
    private Boolean isAvailable = false;

    public Driver(String username, String password, String email, String firstName, String lastName, String licenseNumber) {
        super(null, username, password, email, firstName, lastName, null);
        this.licenseNumber = licenseNumber;
    }

    public void updateRating(double newRating) {
        this.rating = (this.rating * this.numberOfRatings + newRating) / (this.numberOfRatings + 1);
        this.numberOfRatings++;
    }
}


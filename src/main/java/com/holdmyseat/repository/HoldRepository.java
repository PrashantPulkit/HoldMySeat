package com.holdmyseat.repository;

import com.holdmyseat.entity.Hold;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HoldRepository extends JpaRepository<Hold, String> {}

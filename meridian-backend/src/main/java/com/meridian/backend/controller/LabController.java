package com.meridian.backend.controller;

import com.meridian.backend.dto.LabRequest;
import com.meridian.backend.dto.LabResponse;
import com.meridian.backend.service.StrategyLabService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Trying trading ideas on past prices. Nothing here places an order or touches an account.
@RestController
@RequestMapping("/api/lab")
public class LabController {

    private final StrategyLabService lab;

    public LabController(StrategyLabService lab) {
        this.lab = lab;
    }

    /** A POST because the prices can be the user's own file, not because anything is saved. */
    @PostMapping("/search")
    public LabResponse search(@RequestBody LabRequest request) {
        return lab.search(request);
    }
}

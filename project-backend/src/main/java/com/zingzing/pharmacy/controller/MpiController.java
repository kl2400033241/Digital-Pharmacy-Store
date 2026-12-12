package com.zingzing.pharmacy.controller;

import com.zingzing.pharmacy.dto.MpiDtos.MpiRunDto;
import com.zingzing.pharmacy.dto.MpiDtos.MpiRunRequest;
import com.zingzing.pharmacy.dto.MpiDtos.MpiRuntimeDto;
import com.zingzing.pharmacy.exception.ApiException;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.service.MpiBatchService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Admin-only trigger for the parallel MPI batch jobs on the digital_pharmacy database. */
@RestController
@RequestMapping("/api/admin/mpi")
@PreAuthorize("hasRole('ADMIN')")
public class MpiController {

    private final MpiBatchService mpiBatchService;

    public MpiController(MpiBatchService mpiBatchService) {
        this.mpiBatchService = mpiBatchService;
    }

    @GetMapping("/runtime")
    public MpiRuntimeDto runtime() {
        return mpiBatchService.runtime();
    }

    @PostMapping("/jobs")
    public MpiRunDto run(@Valid @RequestBody(required = false) MpiRunRequest request,
                         @AuthenticationPrincipal AppUserPrincipal principal) {
        MpiRunRequest r = request == null ? new MpiRunRequest(null, null) : request;
        return mpiBatchService.run(r.job(), r.ranks(), principal.getUsername());
    }

    @GetMapping("/jobs/latest")
    public MpiRunDto latest() {
        MpiRunDto last = mpiBatchService.lastRun();
        if (last == null) {
            throw ApiException.notFound("No MPI batch job has run since the server started.");
        }
        return last;
    }
}

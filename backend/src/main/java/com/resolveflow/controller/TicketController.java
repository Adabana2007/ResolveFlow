package com.resolveflow.controller;

import com.resolveflow.common.api.ApiResponse;
import com.resolveflow.common.api.PageResponse;
import com.resolveflow.model.dto.CreateCommentDTO;
import com.resolveflow.model.dto.CreateTicketDTO;
import com.resolveflow.model.dto.RateTicketDTO;
import com.resolveflow.model.dto.ReassignTicketDTO;
import com.resolveflow.model.dto.TransitionTicketDTO;
import com.resolveflow.model.dto.UpdateTicketPriorityDTO;
import com.resolveflow.model.query.TicketPageQuery;
import com.resolveflow.model.vo.TicketCommentVO;
import com.resolveflow.model.vo.TicketDetailVO;
import com.resolveflow.model.vo.TicketSummaryVO;
import com.resolveflow.service.TicketService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 工单大厅、并发抢单、状态流转与沟通记录控制器。 */
@RestController
@RequestMapping("/api/v1/tickets")
@RequiredArgsConstructor
public class TicketController {

    private final TicketService ticketService;

    @PostMapping
    public ApiResponse<TicketDetailVO> createTicket(@Valid @RequestBody CreateTicketDTO dto) {
        return ApiResponse.ok(ticketService.createTicket(dto));
    }

    @GetMapping
    public ApiResponse<PageResponse<TicketSummaryVO>> listTickets(@Valid @ModelAttribute TicketPageQuery query) {
        return ApiResponse.ok(ticketService.listTickets(query));
    }

    @GetMapping("/{ticketId}")
    public ApiResponse<TicketDetailVO> getTicketDetail(@PathVariable Long ticketId) {
        return ApiResponse.ok(ticketService.getTicketDetail(ticketId));
    }

    @PostMapping("/{ticketId}/claim")
    @PreAuthorize("hasAnyRole('L1_AGENT','L2_EXPERT','ADMIN')")
    public ApiResponse<TicketDetailVO> claimTicket(@PathVariable Long ticketId) {
        return ApiResponse.ok(ticketService.claimTicket(ticketId));
    }

    @PostMapping("/{ticketId}/transition")
    public ApiResponse<TicketDetailVO> transitionStatus(
            @PathVariable Long ticketId,
            @Valid @RequestBody TransitionTicketDTO dto) {
        return ApiResponse.ok(ticketService.transitionStatus(ticketId, dto));
    }

    @PostMapping("/{ticketId}/comments")
    public ApiResponse<TicketCommentVO> addComment(
            @PathVariable Long ticketId,
            @Valid @RequestBody CreateCommentDTO dto) {
        return ApiResponse.ok(ticketService.addComment(ticketId, dto));
    }

    @PostMapping("/{ticketId}/reassign")
    @PreAuthorize("hasAnyRole('L1_AGENT','L2_EXPERT','ADMIN')")
    public ApiResponse<TicketDetailVO> reassignTicket(
            @PathVariable Long ticketId,
            @Valid @RequestBody ReassignTicketDTO dto) {
        return ApiResponse.ok(ticketService.reassignTicket(ticketId, dto));
    }

    @PutMapping("/{ticketId}/priority")
    @PreAuthorize("hasAnyRole('L1_AGENT','L2_EXPERT','ADMIN')")
    public ApiResponse<TicketDetailVO> updatePriority(
            @PathVariable Long ticketId,
            @Valid @RequestBody UpdateTicketPriorityDTO dto) {
        return ApiResponse.ok(ticketService.updatePriority(ticketId, dto));
    }

    @PostMapping("/{ticketId}/rate")
    public ApiResponse<TicketDetailVO> rateTicket(
            @PathVariable Long ticketId,
            @Valid @RequestBody RateTicketDTO dto) {
        return ApiResponse.ok(ticketService.rateTicket(ticketId, dto));
    }
}

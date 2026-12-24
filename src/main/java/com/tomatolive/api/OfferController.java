package com.tomatolive.api;

import com.tomatolive.dispatch.DispatchService;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/offers")
public class OfferController {
    private final DispatchService dispatch;

    public OfferController(DispatchService dispatch) {
        this.dispatch = dispatch;
    }

    public record AcceptOfferRequest(UUID riderId) {}

    @PostMapping("/{offerId}/accept")
    public Map<String, Object> accept(@PathVariable UUID offerId, @RequestBody AcceptOfferRequest req) {
        dispatch.accept(req.riderId(), offerId);
        return Map.of("offerId", offerId, "riderId", req.riderId(), "status", "ACCEPTED");
    }
}

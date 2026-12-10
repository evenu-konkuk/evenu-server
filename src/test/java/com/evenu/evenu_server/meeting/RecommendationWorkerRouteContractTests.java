package com.evenu.evenu_server.meeting;

import com.evenu.evenu_server.external.ExternalHttp;
import com.evenu.evenu_server.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RecommendationWorkerRouteContractTests {

	@Test
	void doesNotFallbackToKakaoWhenArrivalProviderIsMissing() {
		var calculations = mock(CalculationService.class);
		var http = mock(ExternalHttp.class);
		var ai = mock(AiRecommendationClient.class);
		var json = JsonMapper.builder().build();
		var kakao = new KakaoTransitClient(http, json, "http://example.test/v2/routing/publictraffic", "stub-key");
		var worker = new RecommendationWorker(calculations, http, json, ai, kakao, 8, "", "");
		var ticket = new CalculationService.Ticket(1, 2);
		when(calculations.claim()).thenReturn(new CalculationService.Work(ticket, "calculation", """
				{"meetingId":2,"meetingAt":"2026-12-11T10:00:00Z","purposes":["MEAL"],"origins":[]}
				"""));
		when(calculations.acquire(ticket)).thenReturn(true);

		worker.runNext();

		verify(calculations).finish(ticket, null, ErrorCode.ROUTE_PROVIDER_UNAVAILABLE);
		verifyNoInteractions(http, ai);
	}
}

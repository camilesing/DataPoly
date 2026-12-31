// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.dto.ResultEntity;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.dto.NameValueBaseResponse;
import com.cs.core.dto.TestAlarmConfigRequest;
import com.cs.core.dto.UpdateAlarmConfigRequest;
import com.cs.core.executor.UnifyAlarmOpsService;
import com.cs.manager.service.PermissionService;
import com.cs.persistence.entity.UnifyAlarmEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Alarm config endpoints are thin delegations over {@link UnifyAlarmOpsService}: reads wrap
 * the service value, writes return plain success once the service call went through.
 */
public class UnifyAlarmControllerTest {

    private StubUnifyAlarmOpsService service;
    private UnifyAlarmController controller;

    @Before
    public void setUp() {
        service = new StubUnifyAlarmOpsService();
        controller = new UnifyAlarmController();
        DataTaskTestSupport.setField(controller, "unifyAlarmOpsService", service);
        // every test starts as an administrator, which used to be the only reader
        DataTaskTestSupport.setField(controller, "permissionService", new PermissionService() {
            @Override
            public boolean isAdmin(Authentication authentication) {
                return true;
            }
        });
    }

    /**
     * The detail call decides by the CALLER's role which form of the webhook address leaves the server:
     * an administrator gets the stored row as it is (the service is asked for the unmasked form).
     */
    @Test
    public void anAdministratorGetsTheDetailThroughTheUnmaskedRead() {
        UnifyAlarmEntity entity = new UnifyAlarmEntity();
        service.configResult = entity;
        assertSame(entity, controller.getUnifyAlarmConfig().getData());
        assertEquals("the administrator reads the stored address", 1, service.unmaskedReads);
        assertEquals("and never the masked copy", 0, service.maskedReads);
    }

    /**
     * A USER that may read the alarm page must not receive the query string of the webhook — on DingTalk
     * and Feishu it carries the token that lets anyone post to that group. The page itself stays readable.
     */
    @Test
    public void anOrdinaryReaderGetsTheMaskedRead() {
        UnifyAlarmEntity masked = new UnifyAlarmEntity();
        masked.setEndpoint("https://oapi.dingtalk.com/robot/send?***");
        service.maskedResult = masked;
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "reader", "n/a", java.util.Collections.singletonList(
                        new SimpleGrantedAuthority(com.cs.common.consts.UserRole.USER.authority()))));
        DataTaskTestSupport.setField(controller, "permissionService", new PermissionService());
        try {
            ResultEntity<UnifyAlarmEntity> result = controller.getUnifyAlarmConfig();

            assertSame(masked, result.getData());
            assertEquals("https://oapi.dingtalk.com/robot/send?***", result.getData().getEndpoint());
            assertEquals(1, service.maskedReads);
            assertEquals("the real address is not even loaded for this caller", 0, service.unmaskedReads);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    public void detailReturnsStoredConfig() {
        UnifyAlarmEntity entity = new UnifyAlarmEntity();
        service.configResult = entity;
        ResultEntity<UnifyAlarmEntity> result = controller.getUnifyAlarmConfig();
        assertSame(entity, result.getData());
    }

    @Test
    public void exampleDataModelReturnsServiceList() {
        NameValueBaseResponse row = NameValueBaseResponse.builder().key("path").value("/api/x").build();
        service.exampleResult = Collections.singletonList(row);
        ResultEntity<List<NameValueBaseResponse>> result = controller.getExampleDataModel();
        assertSame(row, result.getData().get(0));
    }

    @Test
    public void testConfigDelegatesRequest() {
        TestAlarmConfigRequest request = new TestAlarmConfigRequest();
        ResultEntity result = controller.testUnifyAlarmConfig(request);
        assertSame(request, service.testRequest);
        assertEquals(Integer.valueOf(0), result.getCode());
    }

    @Test
    public void saveConfigDelegatesRequest() {
        UpdateAlarmConfigRequest request = new UpdateAlarmConfigRequest();
        ResultEntity result = controller.saveUnifyAlarmConfig(request);
        assertSame(request, service.updateRequest);
        assertEquals(Integer.valueOf(0), result.getCode());
    }

    private static class StubUnifyAlarmOpsService extends UnifyAlarmOpsService {
        UnifyAlarmEntity configResult;
        UnifyAlarmEntity maskedResult;
        int unmaskedReads;
        int maskedReads;
        List<NameValueBaseResponse> exampleResult = Collections.emptyList();

        TestAlarmConfigRequest testRequest;
        UpdateAlarmConfigRequest updateRequest;

        @Override
        public UnifyAlarmEntity getUnifyAlarmConfig(boolean maskEndpointQuery) {
            if (maskEndpointQuery) {
                maskedReads++;
                return maskedResult;
            }
            return getUnifyAlarmConfig();
        }

        @Override
        public UnifyAlarmEntity getUnifyAlarmConfig() {
            unmaskedReads++;
            return configResult;
        }

        @Override
        public List<NameValueBaseResponse> getExampleDataModel() {
            return exampleResult;
        }

        @Override
        public void testUnifyAlarmConfig(TestAlarmConfigRequest request) {
            testRequest = request;
        }

        @Override
        public void updateUnifyAlarmConfig(UpdateAlarmConfigRequest request) {
            updateRequest = request;
        }
    }
}

package neatlogic.module.process.schedule.plugin;

import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.process.dto.ProcessTaskStepTimerVo;
import neatlogic.framework.scheduler.core.JobBase;
import neatlogic.framework.scheduler.core.SchedulerManager;
import neatlogic.framework.scheduler.dto.JobObject;
import neatlogic.framework.scheduler.enums.JobLoadTriggerType;
import neatlogic.module.process.dao.mapper.processtask.ProcessTaskMapper;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Proxy;
import java.util.Date;

import static org.junit.Assert.*;

public class ProcessTaskStepTimerCompleteJobTest {
    private final ProcessTaskStepTimerCompleteJob job = new ProcessTaskStepTimerCompleteJob();
    private JobObject scheduled;

    @Test
    public void successfulLoadDoesNotOverwriteBusinessTime() {
        Date planned = new Date(System.currentTimeMillis() + 60000);
        reload(planned, new Date(planned.getTime() + 1000), JobLoadTriggerType.INITIAL_CREATE);
        assertEquals(planned, scheduled.getBeginTime());
    }

    @Test
    public void skippedOrFailedLoadDoesNotClearBusinessTime() {
        Date planned = new Date(System.currentTimeMillis() + 60000);
        reload(planned, null, JobLoadTriggerType.SERVER_RESTART);
        assertEquals(planned, scheduled.getBeginTime());
    }

    @Test
    public void expiredTimerSchedulesImmediateCatchUpWithoutChangingOriginalTime() {
        long before = System.currentTimeMillis();
        reload(new Date(1), new Date(), JobLoadTriggerType.SERVER_RESTART);
        assertTrue(scheduled.getBeginTime().getTime() >= before);
        assertTrue(scheduled.getBeginTime().getTime() <= System.currentTimeMillis());
        assertEquals(Integer.valueOf(0), scheduled.getRepeatCount());
    }

    private void reload(Date planned, Date loadResult, JobLoadTriggerType triggerType) {
        ProcessTaskStepTimerVo timer = new ProcessTaskStepTimerVo();
        timer.setProcessTaskStepId(20L);
        timer.setTriggerTime(planned);
        job.processTaskMapper = (ProcessTaskMapper) Proxy.newProxyInstance(
                ProcessTaskMapper.class.getClassLoader(), new Class<?>[]{ProcessTaskMapper.class},
                (proxy, method, args) -> {
                    // 加载只允许读取定时器，任何回写都会使测试失败。
                    assertEquals("getProcessTaskStepTimerByProcessTaskStepId", method.getName());
                    assertEquals(timer.getProcessTaskStepId(), args[0]);
                    return timer;
                });
        Object previous = ReflectionTestUtils.getField(JobBase.class, "schedulerManager");
        TenantContext.init("timer-test");
        try {
            ReflectionTestUtils.setField(JobBase.class, "schedulerManager", new SchedulerManager() {
                @Override
                public Date loadJob(JobObject jobObject, JobLoadTriggerType type) {
                    assertEquals(triggerType, type);
                    scheduled = jobObject;
                    return loadResult;
                }
            });
            job.reloadJob(new JobObject.Builder("20", job.getGroupName(), job.getClassName(), "timer-test").build(), triggerType);
            assertNotNull(scheduled);
            assertSame(planned, timer.getTriggerTime());
        } finally {
            ReflectionTestUtils.setField(JobBase.class, "schedulerManager", previous);
            TenantContext.get().release();
        }
    }
}

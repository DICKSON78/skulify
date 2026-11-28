package org.example.school_wallet.operations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.example.school_wallet.academic.NotificationService;
import org.example.school_wallet.academic.Student;
import org.example.school_wallet.academic.StudentRepository;
import org.example.school_wallet.academic.Teacher;
import org.example.school_wallet.academic.TeacherRepository;
import org.example.school_wallet.common.error.ApiException;
import org.example.school_wallet.security.AuthenticatedUser;
import org.example.school_wallet.security.CurrentUser;
import org.example.school_wallet.security.ResourceAccessPolicy;
import org.example.school_wallet.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class CashWithdrawalServiceTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void cashRequestStaffCanCreateAndConfirmPayout() {
        EntityManager em = mock(EntityManager.class);
        OperationsSupport support = mock(OperationsSupport.class);
        PocketMoneyService pocket = mock(PocketMoneyService.class);
        TeacherRepository teachers = mock(TeacherRepository.class);
        StudentRepository students = mock(StudentRepository.class);
        NotificationService notifications = mock(NotificationService.class);
        ResourceAccessPolicy access = new ResourceAccessPolicy();
        CashWithdrawalService service = new CashWithdrawalService(
                em, support, pocket, teachers, students, notifications, access);

        UUID tenantId = UUID.randomUUID();
        UUID cashierId = UUID.randomUUID();
        authenticate(new AuthenticatedUser(cashierId, tenantId, "cashier", "Cashier",
                Set.of(Role.CASHIER), false));

        UUID studentId = UUID.randomUUID();
        UUID teacherId = UUID.randomUUID();
        Student student = new Student();
        student.setId(studentId);
        student.setTenantId(tenantId);
        student.setFirstName("Asha");
        student.setLastName("Nyerere");
        student.setStudentCode("S-1");
        Teacher teacher = new Teacher();
        teacher.setId(teacherId);
        teacher.setTenantId(tenantId);
        teacher.setFirstName("John");
        teacher.setLastName("Teacher");
        teacher.setPhone("0712000000");

        PocketCard card = new PocketCard();
        card.setId(UUID.randomUUID());
        card.setStudentId(studentId);
        card.setBalance(new BigDecimal("5000.00"));

        when(support.uuid(any())).thenAnswer(inv -> {
            Object arg = inv.getArgument(0);
            if (arg == null) return null;
            try { return UUID.fromString(String.valueOf(arg)); } catch (Exception e) { return null; }
        });
        when(support.student(studentId)).thenReturn(student);
        when(support.amount(any(), any(BigDecimal.class))).thenReturn(new BigDecimal("2000"));
        when(support.text(any())).thenAnswer(inv -> {
            Object arg = inv.getArgument(0);
            return arg == null ? "" : String.valueOf(arg);
        });
        when(support.now()).thenReturn(LocalDateTime.now().toString());
        when(teachers.findByUserId(cashierId)).thenReturn(Optional.empty());
        when(teachers.findById(teacherId)).thenReturn(Optional.of(teacher));
        when(pocket.activeCard(studentId)).thenReturn(card);

        CashWithdrawalRequest created = service.create(Map.of(
                "studentId", studentId.toString(),
                "teacherId", teacherId.toString(),
                "amount", "2000",
                "reason", "School trip"));

        assertEquals(CashWithdrawalRequest.Status.PENDING, created.getStatus());
        assertEquals(new BigDecimal("2000"), created.getAmount());

        CashWithdrawalRequest request = new CashWithdrawalRequest();
        request.setId(UUID.randomUUID());
        request.setStudentId(studentId);
        request.setTeacherId(teacherId);
        request.setAmount(new BigDecimal("2000"));
        request.setStatus(CashWithdrawalRequest.Status.APPROVED);
        request.setPayoutReference("PAY-123");
        when(em.find(CashWithdrawalRequest.class, request.getId())).thenReturn(request);
        when(students.findById(studentId)).thenReturn(Optional.of(student));

        CashWithdrawalRequest paid = service.payout(request.getId(), "AGENT-1", "Collected");
        assertEquals(CashWithdrawalRequest.Status.PAID, paid.getStatus());
        assertEquals("AGENT-1", paid.getAgentCode());
        verify(em).merge(request);
    }

    @Test
    void cashRequestStaffCannotDecideApproval() {
        EntityManager em = mock(EntityManager.class);
        OperationsSupport support = mock(OperationsSupport.class);
        PocketMoneyService pocket = mock(PocketMoneyService.class);
        TeacherRepository teachers = mock(TeacherRepository.class);
        StudentRepository students = mock(StudentRepository.class);
        NotificationService notifications = mock(NotificationService.class);
        ResourceAccessPolicy access = new ResourceAccessPolicy();
        CashWithdrawalService service = new CashWithdrawalService(
                em, support, pocket, teachers, students, notifications, access);

        UUID tenantId = UUID.randomUUID();
        authenticate(new AuthenticatedUser(UUID.randomUUID(), tenantId, "cashier", "Cashier",
                Set.of(Role.CASHIER), false));

        CashWithdrawalRequest request = new CashWithdrawalRequest();
        request.setId(UUID.randomUUID());
        request.setStudentId(UUID.randomUUID());
        request.setTeacherId(UUID.randomUUID());
        request.setAmount(new BigDecimal("1000"));
        request.setStatus(CashWithdrawalRequest.Status.PENDING);
        when(em.find(CashWithdrawalRequest.class, request.getId())).thenReturn(request);

        ApiException ex = assertThrows(ApiException.class, () -> service.decide(request.getId(), "APPROVE", "ok"));
        assertEquals(403, ex.getStatus().value());
    }

    private void authenticate(AuthenticatedUser user) {
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                user, null, List.of());
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }
}

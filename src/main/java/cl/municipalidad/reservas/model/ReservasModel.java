package cl.municipalidad.reservas.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;

@Entity
@Table(name = "reservas", indexes = @Index(name = "idx_reservas_cancha_fecha", columnList = "idCancha, fechaReserva"))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class ReservasModel {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long idReserva;

    @Column(nullable = false)
    private Integer idCancha;

    @Column(nullable = false)
    private Long idUsuario;

    @Column(nullable = false)
    private LocalDate fechaReserva; 

    @Column(nullable = false)
    private LocalTime horaInicio;

    @Column(nullable = false)
    private LocalTime horaFin;

    @Column(nullable = false)
    private String estadoReserva; // PENDIENTE, CONFIRMADA, CANCELADA

    // No le ponemos nullable = false por si el ms-canchas falla de forma temporal
    private String nombreCanchaForaneo; 

    @Column(name = "referencia_pago", length = 26)
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String referenciaPago;

    @Column(length = 16)
    private String cupon;

    @Column(length = 36)
    private String carrito;

    private Integer montoPagado;

    private Integer precioBloque;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "reserva_implementos", joinColumns = @JoinColumn(name = "reserva_id"),
            indexes = @Index(name = "idx_implemento_bloque", columnList = "idImplemento, fecha, hora"))
    private java.util.List<ImplementoReservado> implementos = new java.util.ArrayList<>();

    // Auditoria
    @Column(name = "fecha_creacion", nullable = false, updatable = false)
    private LocalDateTime fechaCreacion;

    @Column(name = "creado_por", nullable = false, updatable = false)
    private String creadoPor; // Guardará el correo de quien ejecutó la acción

    // Ciclo de vida de reserva
    @PrePersist
    protected void onCreate() {
        this.fechaCreacion = LocalDateTime.now(ZoneOffset.UTC);
        if (this.estadoReserva == null) {
            this.estadoReserva = "PENDIENTE"; 
    }
}
}

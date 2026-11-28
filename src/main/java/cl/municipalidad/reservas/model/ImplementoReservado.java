package cl.municipalidad.reservas.model;

import jakarta.persistence.Embeddable;
import java.time.LocalDate;
import java.time.LocalTime;

@Embeddable
public record ImplementoReservado(Long idImplemento, String nombre, int cantidad, int precioUnitario,
                                 LocalDate fecha, LocalTime hora) {}

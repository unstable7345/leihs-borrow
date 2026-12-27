import React, { useState } from 'react'
import { action } from '@storybook/addon-actions'
import { addDays, differenceInCalendarDays, format } from 'date-fns'
import { es } from 'date-fns/locale'
import SpacesCalendar from './SpacesCalendar'

export default {
  title: 'Feature Components/SpacesCalendar',
  component: SpacesCalendar,
  parameters: { layout: 'padded' }
}

const txt = {
  previousDay: 'Día anterior',
  nextDay: 'Día siguiente',
  today: 'Hoy',
  chooseDay: 'Elegir un día',
  previousMonth: 'Mes anterior',
  nextMonth: 'Mes siguiente',
  filter: 'Tipo de espacio',
  all: 'Todos',
  loading: 'Cargando…',
  noSpaces: 'No hay espacios que puedas reservar.',
  free: 'Libre',
  busy: 'Ocupado',
  yours: 'Tu reserva',
  pending: 'En aprobación',
  mine: 'Mis reservas',
  mineLoading: 'Cargando tus reservas…',
  mineNone: 'No tienes espacios reservados.',
  mineShow: 'Ver este día',
  mineOrder: 'Pedido',
  mineAll: 'Ver todos los pedidos',
  past: 'Ya pasó',
  closed: 'Cerrado',
  outsideHours: 'Fuera de horario',
  wholeDaysOnly: 'Solo por días',
  hint: 'Toca el nombre de un espacio para reservarlo.',
  hintSelect:
    'Arrastra sobre las horas libres de un espacio para reservarlas (en el móvil, toca la hora de inicio). El nombre abre su ficha.'
}

// steps of 30 minutes from 09:00 to 21:00, occupied within the given [from, to) times
const steps = (...busy) => {
  const pad = n => String(n).padStart(2, '0')
  const t = m => `${pad(Math.floor(m / 60))}:${pad(m % 60)}`
  const min = s => Number(s.slice(0, 2)) * 60 + Number(s.slice(3))
  const result = []
  for (let m = 9 * 60; m < 21 * 60; m += 30) {
    const occupied = busy.some(([from, to]) => m >= min(from) && m < min(to))
    result.push({ startTime: t(m), endTime: t(m + 30), quantity: occupied ? 0 : 1 })
  }
  return result
}

const sampleSpaces = [
  { id: 'b1', name: 'Buc 1', categoryName: 'Bucs', steps: steps(['09:00', '11:00'], ['15:00', '17:30']) },
  { id: 'b2', name: 'Buc 2', categoryName: 'Bucs', steps: steps(['11:00', '15:00'], ['15:00', '19:00']) },
  { id: 'b3', name: 'Buc 3', categoryName: 'Bucs', steps: steps(['11:00', '13:30'], ['13:30', '18:00']) },
  {
    id: 'b4',
    name: 'Buc 4',
    categoryName: 'Bucs',
    steps: steps(['09:30', '12:00'], ['12:00', '14:30'], ['14:30', '17:00'])
  },
  { id: 'b5', name: 'Buc 5', categoryName: 'Bucs', steps: steps(['13:00', '15:00'], ['15:00', '18:00']) },
  { id: 'b6', name: 'Buc 6', categoryName: 'Bucs', steps: steps(['16:00', '18:00']) },
  { id: 'b7', name: 'Buc 7', categoryName: 'Bucs', steps: steps(['09:30', '11:30'], ['14:00', '16:00']) },
  { id: 'sc', name: 'Sala de Control', categoryName: 'Salas', steps: steps(['09:30', '21:00']) },
  { id: 'sg', name: 'Sala de Grabación', categoryName: 'Salas', steps: steps(['09:30', '21:00']) },
  { id: 'pl', name: 'Plató', categoryName: 'Salas', closed: true, closedInfo: 'Mantenimiento' }
].map(s => ({ ...s, href: '#', maxHours: 4 }))

export const spacesCalendar = () => {
  const [offset, setOffset] = useState(0)
  const [selected, setSelected] = useState(null)
  return (
    <SpacesCalendar
      dayLabel={offset === 0 ? 'viernes, 11 de diciembre de 2026' : `+${offset} días`}
      spaces={sampleSpaces}
      now={offset === 0 ? '09:40' : null}
      canGoBack={offset > 0}
      onPreviousDay={() => setOffset(offset - 1)}
      onNextDay={() => setOffset(offset + 1)}
      onToday={() => setOffset(0)}
      onSelect={selection => {
        action('select')(selection)
        setSelected(selection)
      }}
      selected={selected}
      txt={txt}
    />
  )
}

const today = new Date(2026, 11, 11)

// closed on weekends and 25–26 December
const closedOn = day => {
  if (['12-25', '12-26'].includes(format(day, 'MM-dd'))) return 'Navidad'
  return [0, 6].includes(day.getDay()) ? '' : null
}

const reservation = (id, spaceId, name, startDate, startTime, endTime, more) => ({
  id,
  spaceId,
  name,
  startDate,
  endDate: startDate,
  startTime,
  endTime,
  href: '#',
  ...more
})
const sampleReservations = [
  reservation('r1', 'b2', 'Buc 2', '2026-12-11', '11:00', '15:00'),
  reservation('r2', 'sc', 'Sala de Control', '2026-12-14', '09:30', '12:00', { pending: true }),
  reservation('r3', 'b5', 'Buc 5', '2026-12-17', '13:00', '15:00'),
  reservation('r4', 'pl', 'Plató', '2026-12-21', null, null, { endDate: '2026-12-22' }),
  reservation('r5', 'b1', 'Buc 1', '2027-01-12', '15:00', '17:30'),
  reservation('r6', 'b1', 'Buc 1', '2027-01-19', '15:00', '17:30')
]

export const withMonth = () => {
  const [offset, setOffset] = useState(0)
  const date = addDays(today, offset)
  const closedInfo = closedOn(date)
  return (
    <SpacesCalendar
      dayLabel={format(date, 'PPPP', { locale: es })}
      date={date}
      minDate={today}
      locale={es}
      closedDay={closedOn}
      onChangeDate={day => setOffset(differenceInCalendarDays(day, today))}
      spaces={
        closedInfo === null ? sampleSpaces : sampleSpaces.map(s => ({ ...s, closed: true, closedInfo, steps: [] }))
      }
      canGoBack={offset > 0}
      onPreviousDay={() => setOffset(offset - 1)}
      onNextDay={() => setOffset(offset + 1)}
      onToday={() => setOffset(0)}
      onSelect={action('select')}
      reservations={sampleReservations}
      allReservationsHref="#"
      txt={txt}
    />
  )
}

export const loading = () => (
  <SpacesCalendar
    dayLabel="viernes, 11 de diciembre de 2026"
    spaces={null}
    onPreviousDay={action('previous')}
    onNextDay={action('next')}
    txt={txt}
  />
)

export const noSpaces = () => (
  <SpacesCalendar
    dayLabel="viernes, 11 de diciembre de 2026"
    spaces={[]}
    onPreviousDay={action('previous')}
    onNextDay={action('next')}
    txt={txt}
  />
)

export const closedDay = () => (
  <SpacesCalendar
    dayLabel="viernes, 25 de diciembre de 2026"
    spaces={sampleSpaces.slice(0, 3).map(s => ({ ...s, closed: true, closedInfo: 'Navidad', steps: [] }))}
    onPreviousDay={action('previous')}
    onNextDay={action('next')}
    txt={txt}
  />
)

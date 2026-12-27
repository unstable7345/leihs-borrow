import React, { useEffect, useRef, useState } from 'react'
import PropTypes from 'prop-types'
import cx from 'classnames'
import { format, isSameMonth, parseISO } from 'date-fns'
import SpacesMonth from './SpacesMonth'
import SpacesMine from './SpacesMine'

// The occupancy of a day of all spaces side by side, like the day view of a
// calendar: one column per space, one row per step of 30 minutes. Occupied
// steps in a row are one block that only says "occupied", nothing about who
// reserved.
//
// With onSelect, free times of a space can be selected to reserve them: by
// dragging over them with the mouse, or by tapping (or clicking) the time of
// pick up (one hour then). The selection stops at the first time that is
// not free and at the longest reservation allowed (maxHours of the space).
//
// With onChangeDate, a month to jump to any day is beside the day on wide
// screens, and opens from the label of the day on the others.
//
// With reservations, the ones of the user: they are told apart from the other
// occupied times, marked in the month and listed (below the month on wide
// screens, below the day on the others).

const minutes = time => {
  const [h, m] = time.split(':').map(Number)
  return h * 60 + m
}

// The state of each row for a space: free, busy, past (free steps already
// over) or none (outside the hours of its pool).
const statesOf = (space, rows, now) => {
  const stepsByStart = Object.fromEntries((space.steps || []).map(s => [s.startTime, s]))
  return rows.map(row => {
    const step = stepsByStart[row.startTime]
    if (!step) return 'none'
    if (step.quantity < 1) return 'busy'
    if (now && minutes(step.endTime) <= minutes(now)) return 'past'
    return 'free'
  })
}

// Whether a reservation of the user includes the day ("YYYY-MM-DD"), and there
// the row (without times it is for whole days).
const includesDay = (r, day) => r.startDate <= day && day <= r.endDate
const includesRow = (r, day, row) =>
  includesDay(r, day) &&
  !(r.startTime && r.startDate === day && row.endTime <= r.startTime) &&
  !(r.endTime && r.endDate === day && row.startTime >= r.endTime)

// Consecutive rows in the same state, as {state, from, to} with the indices
// of the rows (to excluded). An occupied block stays one block over the
// current time.
const runsOf = states => {
  const runs = []
  states.forEach((state, i) => {
    const last = runs[runs.length - 1]
    if (last && last.state === state) last.to = i + 1
    else runs.push({ state, from: i, to: i + 1 })
  })
  return runs
}

// The free rows from anchor towards target, as {from, to} (to excluded):
// null when the anchor is not free. Stops before the first row that is not
// free and at maxSteps rows.
const freeRange = (states, anchor, target, maxSteps) => {
  if (states[anchor] !== 'free') return null
  const dir = target >= anchor ? 1 : -1
  let end = anchor
  while (
    end !== target &&
    states[end + dir] === 'free' &&
    (!maxSteps || Math.abs(end + dir - anchor) + 1 <= maxSteps)
  ) {
    end += dir
  }
  return { from: Math.min(anchor, end), to: Math.max(anchor, end) + 1 }
}

// The row under the pointer in a column spanning all rows.
const rowAt = (event, element, rowCount) => {
  const rect = element.getBoundingClientRect()
  const i = Math.floor(((event.clientY - rect.top) / rect.height) * rowCount)
  return Math.min(Math.max(i, 0), rowCount - 1)
}

// Every step of the day of any space, in order (pools may have other hours).
const rowsOf = spaces => {
  const byStart = {}
  spaces.forEach(space => (space.steps || []).forEach(s => (byStart[s.startTime] = s)))
  return Object.values(byStart).sort((a, b) => minutes(a.startTime) - minutes(b.startTime))
}

const SpacesCalendar = ({
  dayLabel,
  date,
  minDate,
  locale,
  closedDay,
  onChangeDate,
  spaces,
  now,
  onPreviousDay,
  onNextDay,
  onToday,
  canGoBack = true,
  canGoForward = true,
  onSelect,
  selected,
  reservations,
  allReservationsHref,
  txt
}) => {
  const [category, setCategory] = useState(null)
  // while selecting: {spaceId, anchor, target, touch}
  const [drag, setDrag] = useState(null)
  useEffect(() => setDrag(null), [dayLabel])

  const hasMonth = !!onChangeDate && !!date
  // open from the label of the day (on wide screens the month always shows)
  const [monthOpen, setMonthOpen] = useState(false)
  // showing another month than the one of the day
  const [monthBrowsed, setMonthBrowsed] = useState(false)
  // counts up to bring the month back to the one of the day
  const [monthResets, setMonthResets] = useState(0)
  const dayRef = useRef()
  const monthRef = useRef()

  const resetMonth = () => {
    setMonthBrowsed(false)
    setMonthResets(n => n + 1)
  }
  const goTo = callback => () => {
    if (monthBrowsed) resetMonth()
    callback()
  }

  useEffect(() => {
    if (!monthOpen) return
    const closeOutside = e => {
      if (![dayRef, monthRef].some(ref => ref.current && ref.current.contains(e.target))) setMonthOpen(false)
    }
    const closeOnEscape = e => e.key === 'Escape' && setMonthOpen(false)
    document.addEventListener('mousedown', closeOutside)
    document.addEventListener('keydown', closeOnEscape)
    return () => {
      document.removeEventListener('mousedown', closeOutside)
      document.removeEventListener('keydown', closeOnEscape)
    }
  }, [monthOpen])

  const hasMine = reservations !== undefined
  const mine = reservations || []
  const day = date ? format(date, 'yyyy-MM-dd') : null
  // the occupied rows of the user have their reservation as state
  const withMine = (space, states) => {
    const own = day ? mine.filter(r => r.spaceId === space.id && includesDay(r, day)) : []
    return states.map((state, i) => (state === 'busy' && own.find(r => includesRow(r, day, rows[i]))) || state)
  }
  // the first day of it that can be shown
  const startDayOf = r => {
    const first = minDate ? format(minDate, 'yyyy-MM-dd') : r.startDate
    return r.startDate < first ? first : r.startDate
  }
  // the space to bring into sight once its day is there
  const [sought, setSought] = useState(null)
  const scrollRef = useRef()
  useEffect(() => {
    if (!sought || sought.day !== day || !scrollRef.current) return
    const head = [...scrollRef.current.querySelectorAll('[data-space]')].find(e => e.dataset.space === sought.spaceId)
    // beside the column of the times, which always stays in sight
    if (head)
      scrollRef.current.scrollLeft = head.offsetLeft - scrollRef.current.querySelector('[data-times]').offsetWidth
    setSought(null)
  }, [sought, day, spaces])

  const showReservation = r => {
    // its space may be filtered out
    setCategory(null)
    goTo(() => onChangeDate(parseISO(startDayOf(r))))()
    setSought({ spaceId: r.spaceId, day: startDayOf(r) })
    // the list is below the day on small screens
    dayRef.current.scrollIntoView({ block: 'nearest' })
  }

  const categories = spaces ? [...new Set(spaces.map(s => s.categoryName).filter(Boolean))] : []
  const shown = spaces ? spaces.filter(s => !category || s.categoryName === category) : []
  const rows = rowsOf(shown)

  const nowRow = now
    ? rows.findIndex(r => minutes(r.startTime) <= minutes(now) && minutes(now) < minutes(r.endTime))
    : -1
  const nowOffset = nowRow >= 0 ? (minutes(now) - minutes(rows[nowRow].startTime)) / 30 : 0

  const bookable = space =>
    !!onSelect && space.bookable !== false && !space.closed && !!space.steps && space.steps.length > 0
  const anyBookable = shown.some(bookable)
  const maxStepsOf = space => (space.maxHours ? space.maxHours * 2 : null)

  // The range being selected, or the one selected before (rows as indices)
  const selection = (() => {
    if (drag) {
      const space = shown.find(s => s.id === drag.spaceId)
      if (!space) return null
      const range = freeRange(statesOf(space, rows, now), drag.anchor, drag.target, maxStepsOf(space))
      return range && { space, ...range }
    }
    if (selected) {
      const space = shown.find(s => s.id === selected.spaceId)
      const from = rows.findIndex(r => r.startTime === selected.startTime)
      const last = rows.findIndex(r => r.endTime === selected.endTime)
      return space && from >= 0 && last >= from ? { space, from, to: last + 1 } : null
    }
    return null
  })()

  const finish = (space, range) => {
    setDrag(null)
    if (range) {
      onSelect({ spaceId: space.id, startTime: rows[range.from].startTime, endTime: rows[range.to - 1].endTime })
    }
  }

  const pickHandlers = space => {
    const states = () => statesOf(space, rows, now)
    return {
      onPointerDown: e => {
        if (e.pointerType === 'mouse' && e.button !== 0) return
        const row = rowAt(e, e.currentTarget, rows.length)
        if (states()[row] !== 'free') return
        const touch = e.pointerType === 'touch'
        // a touch may still become a scroll (pointercancel); the mouse drags
        if (!touch) {
          e.preventDefault()
          e.currentTarget.setPointerCapture(e.pointerId)
        }
        setDrag({ spaceId: space.id, anchor: row, target: row, touch })
      },
      onPointerMove: e => {
        if (!drag || drag.spaceId !== space.id || drag.touch) return
        const row = rowAt(e, e.currentTarget, rows.length)
        if (row !== drag.target) setDrag({ ...drag, target: row })
      },
      onPointerUp: () => {
        if (!drag || drag.spaceId !== space.id) return
        // tapped or clicked without dragging: one hour from that time (or
        // what is free of it)
        const target = drag.touch || drag.target === drag.anchor ? drag.anchor + 1 : drag.target
        finish(space, freeRange(states(), drag.anchor, target, maxStepsOf(space)))
      },
      onPointerCancel: () => setDrag(null)
    }
  }

  return (
    <div className={cx('spaces-calendar', { 'spaces-calendar--with-month': hasMonth })}>
      {hasMonth && (
        <div ref={monthRef} className={cx('spaces-calendar__month', { 'spaces-calendar__month--open': monthOpen })}>
          <SpacesMonth
            key={`${format(date, 'yyyy-MM')}-${monthResets}`}
            date={date}
            minDate={minDate}
            locale={locale}
            closedDay={closedDay}
            reservedDay={d => mine.some(r => includesDay(r, format(d, 'yyyy-MM-dd')))}
            onChange={day => {
              setMonthOpen(false)
              setMonthBrowsed(false)
              onChangeDate(day)
            }}
            onShownMonthChange={shown => setMonthBrowsed(!isSameMonth(shown, date))}
            txt={txt}
          />
        </div>
      )}

      <div className="spaces-calendar__main">
        <div className="spaces-calendar__toolbar">
          <div className="spaces-calendar__day" ref={dayRef}>
            <button
              type="button"
              className="spaces-calendar__nav"
              onClick={goTo(onPreviousDay)}
              disabled={!canGoBack}
              aria-label={txt.previousDay}
              title={txt.previousDay}
            >
              ‹
            </button>
            <div className="spaces-calendar__title">
              {hasMonth && (
                <button
                  type="button"
                  className="spaces-calendar__title-button"
                  onClick={() => setMonthOpen(!monthOpen)}
                  aria-expanded={monthOpen}
                  title={txt.chooseDay}
                >
                  {dayLabel}
                </button>
              )}
              <span className="spaces-calendar__title-text">{dayLabel}</span>
            </div>
            <button
              type="button"
              className="spaces-calendar__nav"
              onClick={goTo(onNextDay)}
              disabled={!canGoForward}
              aria-label={txt.nextDay}
              title={txt.nextDay}
            >
              ›
            </button>
            {onToday && (
              <button
                type="button"
                className="btn btn-secondary btn-sm ms-2"
                onClick={goTo(onToday)}
                disabled={!canGoBack && !monthBrowsed}
              >
                {txt.today}
              </button>
            )}
          </div>

          {categories.length > 1 && (
            <div className="spaces-calendar__filter" role="group" aria-label={txt.filter}>
              {[null, ...categories].map(c => (
                <button
                  key={c || ''}
                  type="button"
                  className={cx('btn btn-sm', c === category ? 'btn-primary' : 'btn-secondary')}
                  aria-pressed={c === category}
                  onClick={() => setCategory(c)}
                >
                  {c || txt.all}
                </button>
              ))}
            </div>
          )}
        </div>

        {!spaces ? (
          <div className="spaces-calendar__message">{txt.loading}</div>
        ) : spaces.length === 0 ? (
          <div className="spaces-calendar__message">{txt.noSpaces}</div>
        ) : (
          <>
            <div className="spaces-calendar__scroll" ref={scrollRef}>
              <div
                className="spaces-calendar__grid"
                style={{
                  gridTemplateColumns: `3.5rem repeat(${shown.length}, minmax(6.5rem, 1fr))`,
                  // a day without hours (e.g. all closed) still gets room for its message
                  gridTemplateRows: rows.length
                    ? `auto repeat(${rows.length}, var(--spaces-calendar-row))`
                    : 'auto 8rem'
                }}
              >
                <div className="spaces-calendar__corner" data-times style={{ gridRow: 1, gridColumn: 1 }} />
                {shown.map((space, j) => (
                  <div
                    key={space.id}
                    data-space={space.id}
                    className="spaces-calendar__head"
                    style={{ gridRow: 1, gridColumn: j + 2 }}
                  >
                    {space.href ? (
                      <a href={space.href} className="spaces-calendar__name">
                        {space.name}
                      </a>
                    ) : (
                      <span className="spaces-calendar__name">{space.name}</span>
                    )}
                    {space.subtitle && <div className="spaces-calendar__subtitle">{space.subtitle}</div>}
                  </div>
                ))}

                {rows.map((row, i) => (
                  <React.Fragment key={row.startTime}>
                    <div
                      className={cx('spaces-calendar__time', { 'spaces-calendar__time--first': i === 0 })}
                      style={{ gridRow: i + 2, gridColumn: 1 }}
                    >
                      {row.startTime.endsWith(':00') ? row.startTime : ''}
                    </div>
                    <div
                      className={cx('spaces-calendar__line', {
                        'spaces-calendar__line--hour': row.startTime.endsWith(':00')
                      })}
                      style={{ gridRow: i + 2, gridColumn: `2 / ${shown.length + 2}` }}
                    />
                  </React.Fragment>
                ))}

                {shown.map((space, j) => {
                  const column = j + 2
                  if (space.closed || !space.steps || space.steps.length === 0) {
                    const label = space.closed ? txt.closed : txt.wholeDaysOnly
                    const info = space.closed ? space.closedInfo : null
                    return (
                      <div
                        key={space.id}
                        className={cx('spaces-calendar__block spaces-calendar__block--closed', {
                          'spaces-calendar__block--closed-day': rows.length === 0
                        })}
                        style={{ gridRow: `2 / ${Math.max(rows.length, 1) + 2}`, gridColumn: column }}
                        title={[label, info].filter(Boolean).join(': ')}
                      >
                        <span>{label}</span>
                        {info && <span className="spaces-calendar__info">{info}</span>}
                      </div>
                    )
                  }
                  const blocks = runsOf(withMine(space, statesOf(space, rows, now)))
                    .filter(run => run.state !== 'free')
                    .map(run => {
                      const from = rows[run.from].startTime
                      const to = rows[run.to - 1].endTime
                      const own = typeof run.state === 'object' ? run.state : null
                      const occupied = own || run.state === 'busy'
                      const label = own
                        ? [txt.yours, own.pending && txt.pending].filter(Boolean).join(', ')
                        : { busy: txt.busy, past: txt.past, none: txt.outsideHours }[run.state]
                      return (
                        <div
                          key={`${space.id}-${from}`}
                          className={cx(
                            'spaces-calendar__block',
                            `spaces-calendar__block--${occupied ? 'busy' : run.state}`,
                            {
                              'spaces-calendar__block--mine': own,
                              'spaces-calendar__block--pending': own && own.pending
                            }
                          )}
                          style={{ gridRow: `${run.from + 2} / ${run.to + 2}`, gridColumn: column }}
                          title={`${space.name}, ${from}–${to}: ${label}`}
                          aria-label={`${space.name}, ${from}–${to}: ${label}`}
                        >
                          {occupied && (
                            <>
                              <span>{own ? txt.yours : txt.busy}</span>
                              {run.to - run.from > 1 && (
                                <span className="spaces-calendar__info">
                                  {from}–{to}
                                </span>
                              )}
                              {own && own.pending && <span className="spaces-calendar__info">{txt.pending}</span>}
                            </>
                          )}
                        </div>
                      )
                    })
                  return (
                    <React.Fragment key={space.id}>
                      {bookable(space) && (
                        <div
                          className="spaces-calendar__pick"
                          style={{ gridRow: `2 / ${rows.length + 2}`, gridColumn: column }}
                          {...pickHandlers(space)}
                        />
                      )}
                      {blocks}
                    </React.Fragment>
                  )
                })}

                {selection && (
                  <div
                    className="spaces-calendar__block spaces-calendar__block--selection"
                    style={{
                      gridRow: `${selection.from + 2} / ${selection.to + 2}`,
                      gridColumn: shown.indexOf(selection.space) + 2
                    }}
                  >
                    <span>
                      {rows[selection.from].startTime}–{rows[selection.to - 1].endTime}
                    </span>
                  </div>
                )}

                {nowRow >= 0 && (
                  <div
                    className="spaces-calendar__now"
                    style={{
                      gridRow: nowRow + 2,
                      gridColumn: `1 / ${shown.length + 2}`,
                      marginTop: `calc(${nowOffset} * var(--spaces-calendar-row))`
                    }}
                  >
                    <span>{now}</span>
                  </div>
                )}
              </div>
            </div>

            <div className="spaces-calendar__legend">
              <span>
                <i className="spaces-calendar__swatch" /> {txt.free}
              </span>
              <span>
                <i className="spaces-calendar__swatch spaces-calendar__swatch--busy" /> {txt.busy}
              </span>
              {hasMine && (
                <span>
                  <i className="spaces-calendar__swatch spaces-calendar__swatch--mine" /> {txt.yours}
                </span>
              )}
              <span>
                <i className="spaces-calendar__swatch spaces-calendar__swatch--closed" /> {txt.closed}
              </span>
            </div>
            <p className="spaces-calendar__hint">{anyBookable ? txt.hintSelect : txt.hint}</p>
          </>
        )}
      </div>

      {hasMine && hasMonth && (
        <div className="spaces-calendar__mine">
          <SpacesMine
            reservations={reservations}
            locale={locale}
            onShow={showReservation}
            allHref={allReservationsHref}
            txt={txt}
          />
        </div>
      )}
    </div>
  )
}

SpacesCalendar.propTypes = {
  /** the day shown, e.g. "Friday, 11 December 2026" */
  dayLabel: PropTypes.string.isRequired,
  /** the day shown; with onChangeDate a month to choose another day is shown */
  date: PropTypes.instanceOf(Date),
  /** called with the day chosen in the month */
  onChangeDate: PropTypes.func,
  /** the first day that can be chosen in the month */
  minDate: PropTypes.instanceOf(Date),
  /** date-fns locale of the month */
  locale: PropTypes.object,
  /** (date) => null when open, otherwise why all spaces are closed ("" without a reason) */
  closedDay: PropTypes.func,
  /** null while loading */
  spaces: PropTypes.arrayOf(
    PropTypes.shape({
      id: PropTypes.string.isRequired,
      name: PropTypes.string.isRequired,
      subtitle: PropTypes.string,
      categoryName: PropTypes.string,
      href: PropTypes.string,
      closed: PropTypes.bool,
      closedInfo: PropTypes.string,
      /** false when the user may not reserve it by the hour (e.g. not in a group of its pool) */
      bookable: PropTypes.bool,
      /** the longest reservation the user may make, in hours (null: no limit) */
      maxHours: PropTypes.number,
      steps: PropTypes.arrayOf(
        PropTypes.shape({
          startTime: PropTypes.string.isRequired,
          endTime: PropTypes.string.isRequired,
          quantity: PropTypes.number.isRequired
        })
      )
    })
  ),
  /** "HH:MM" when the day shown is today: marks the time and the steps already over */
  now: PropTypes.string,
  onPreviousDay: PropTypes.func.isRequired,
  onNextDay: PropTypes.func.isRequired,
  onToday: PropTypes.func,
  canGoBack: PropTypes.bool,
  canGoForward: PropTypes.bool,
  /** called with {spaceId, startTime, endTime} when free times of a space were selected */
  onSelect: PropTypes.func,
  /** the selection to keep showing, e.g. while the reservation is being made */
  selected: PropTypes.shape({
    spaceId: PropTypes.string.isRequired,
    startTime: PropTypes.string.isRequired,
    endTime: PropTypes.string.isRequired
  }),
  /** the current and coming reservations of the user, in order: null while loading, nothing about them without it */
  reservations: PropTypes.arrayOf(
    PropTypes.shape({
      id: PropTypes.string.isRequired,
      spaceId: PropTypes.string.isRequired,
      name: PropTypes.string.isRequired,
      /** still to be approved */
      pending: PropTypes.bool,
      /** "YYYY-MM-DD" */
      startDate: PropTypes.string.isRequired,
      endDate: PropTypes.string.isRequired,
      /** "HH:MM", none for whole days */
      startTime: PropTypes.string,
      endTime: PropTypes.string,
      /** its order */
      href: PropTypes.string
    })
  ),
  /** the page with all orders of the user */
  allReservationsHref: PropTypes.string,
  txt: PropTypes.shape({
    previousDay: PropTypes.string,
    nextDay: PropTypes.string,
    today: PropTypes.string,
    chooseDay: PropTypes.string,
    previousMonth: PropTypes.string,
    nextMonth: PropTypes.string,
    filter: PropTypes.string,
    all: PropTypes.string,
    loading: PropTypes.string,
    noSpaces: PropTypes.string,
    free: PropTypes.string,
    busy: PropTypes.string,
    yours: PropTypes.string,
    pending: PropTypes.string,
    mine: PropTypes.string,
    mineLoading: PropTypes.string,
    mineNone: PropTypes.string,
    mineShow: PropTypes.string,
    mineOrder: PropTypes.string,
    mineAll: PropTypes.string,
    past: PropTypes.string,
    closed: PropTypes.string,
    outsideHours: PropTypes.string,
    wholeDaysOnly: PropTypes.string,
    hint: PropTypes.string,
    hintSelect: PropTypes.string
  }).isRequired
}

export default SpacesCalendar

import React, { useEffect, useRef } from 'react'
import PropTypes from 'prop-types'
import cx from 'classnames'
import SquareImage from './SquareImage'
import Spinner from './Spinner'
import { MinusIcon, PlusIcon, TrashIcon } from './Icons'

const BASE_CLASS = 'ui-cart-sidebar'

export default function CartSidebar({
  title,
  summary,
  warning,
  cartHref,
  items = [],
  onAdd,
  onRemove,
  txt = {},
  className,
  ...restProps
}) {
  // one change at a time
  const isBusy = items.some(({ isPending }) => isPending)

  return (
    <aside className={cx('cart-sidebar', className, BASE_CLASS)} aria-label={title} {...restProps}>
      <div className="cart-sidebar__head">
        <div className="cart-sidebar__title">{title}</div>
        <div aria-live="polite">
          <div>{summary}</div>
          {warning && <div className="cart-sidebar__warning">{warning}</div>}
        </div>
        <a href={cartHref} className="btn btn-secondary cart-sidebar__link">
          {txt.goToCart}
        </a>
      </div>
      <ul className="cart-sidebar__items">
        {items.map(item => (
          <CartSidebarItem key={item.id} {...item} isBusy={isBusy} onAdd={onAdd} onRemove={onRemove} txt={txt} />
        ))}
      </ul>
    </aside>
  )
}

function CartSidebarItem({
  id,
  name,
  href,
  imgSrc,
  info,
  isInvalid,
  quantity,
  canAdd = true,
  isPending,
  message,
  isBusy,
  onAdd,
  onRemove,
  txt
}) {
  const messageRef = useRef()
  useEffect(() => {
    // below the last visible item it would go unnoticed
    if (message && messageRef.current) messageRef.current.scrollIntoView({ block: 'nearest' })
  }, [message])

  // `aria-disabled` and not `disabled`, so the button keeps the focus while the change is saved
  const buttonProps = (label, callback) => ({
    type: 'button',
    className: 'cart-sidebar__button',
    title: label,
    'aria-label': `${label}: ${name}`,
    'aria-disabled': isBusy,
    onClick: () => !isBusy && callback && callback(id)
  })

  return (
    <li className="cart-sidebar__item">
      <SquareImage href={href} imgSrc={imgSrc} paddingClassName="p-0" className="rounded" />
      <a href={href} className="cart-sidebar__name" title={name}>
        {name}
      </a>
      {info && <div className={cx('cart-sidebar__info', { 'text-danger': isInvalid })}>{info}</div>}
      <div className="cart-sidebar__quantity">
        <button {...buttonProps(quantity > 1 ? txt.removeOne : txt.remove, onRemove)}>
          {quantity > 1 ? <MinusIcon /> : <TrashIcon />}
        </button>
        <span className="cart-sidebar__number">{isPending ? <Spinner /> : quantity}</span>
        {canAdd ? (
          <button {...buttonProps(txt.addOne, onAdd)}>
            <PlusIcon />
          </button>
        ) : (
          <span className="cart-sidebar__button" />
        )}
      </div>
      {message && (
        <div ref={messageRef} className="cart-sidebar__message" role="status">
          {message}
        </div>
      )}
    </li>
  )
}

CartSidebar.propTypes = {
  /** Heading, e.g. "Cart" */
  title: PropTypes.node,
  /** Below the heading, e.g. "3 items" */
  summary: PropTypes.node,
  /** Below the summary, e.g. "1 invalid item" */
  warning: PropTypes.node,
  /** Target of the "go to cart" button */
  cartHref: PropTypes.string,
  items: PropTypes.arrayOf(
    PropTypes.shape({
      id: PropTypes.string.isRequired,
      name: PropTypes.string.isRequired,
      href: PropTypes.string,
      imgSrc: PropTypes.string,
      /** Small print below the name, e.g. the dates */
      info: PropTypes.node,
      /** Shows the info in red */
      isInvalid: PropTypes.bool,
      quantity: PropTypes.number.isRequired,
      /** Set it to false to leave out the plus button, e.g. when there is only one of it */
      canAdd: PropTypes.bool,
      /** While a change of the quantity is saved */
      isPending: PropTypes.bool,
      /** Below the quantity, e.g. "No more available" */
      message: PropTypes.node
    })
  ),
  /** Called with the id of the item */
  onAdd: PropTypes.func,
  /** Called with the id of the item, to take one away (the last one removes the item) */
  onRemove: PropTypes.func,
  txt: PropTypes.shape({
    goToCart: PropTypes.string,
    addOne: PropTypes.string,
    removeOne: PropTypes.string,
    remove: PropTypes.string
  })
}

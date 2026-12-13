import {
  Button,
  Menu,
  MenuItem,
  MenuTrigger,
  Popover,
} from "react-aria-components";
import { Icon } from "./Icon.jsx";
import styles from "./AccountMenu.module.css";

export function AccountMenu({ user, onSignOut }) {
  return (
    <MenuTrigger>
      <Button className={styles.trigger} aria-label="메뉴 열기">
        <Icon name="menu" size={18} />
        <span>메뉴</span>
      </Button>
      <Popover className={styles.popover} placement="bottom end" offset={8}>
        <div className={styles.account}>
          <span className={styles.profileIcon}>
            <Icon name="user" size={20} />
          </span>
          <div className={styles.accountDetails}>
            <p className={styles.accountLabel}>내 계정</p>
            <strong>{user.login_id}</strong>
            <p className={styles.unit}>
              {user.unit
                ? `${user.unit.building_name} · ${user.unit.name}`
                : "연결된 세대가 없어요"}
            </p>
          </div>
        </div>
        <Menu aria-label="계정 메뉴" className={styles.menu}>
          <MenuItem
            textValue="로그아웃"
            className={styles.item}
            onAction={onSignOut}
          >
            <span className={styles.itemIcon}>
              <Icon name="logout" size={18} />
            </span>
            <span className={styles.itemText}>
              <span>로그아웃</span>
            </span>
          </MenuItem>
        </Menu>
      </Popover>
    </MenuTrigger>
  );
}

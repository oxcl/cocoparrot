import { Icon as Drawn, type IconName } from "../icons";

export type { IconName };

export const Icon = ({ name, size = 20, filled }: { name: IconName; size?: number; filled?: boolean }) => <Drawn name={name} size={size} filled={filled} />;
